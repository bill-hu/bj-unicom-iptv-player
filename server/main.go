// IPTV Web 播放服务器
// 读取仓库的 m3u 播放列表，提供网页频道列表 + 内置 udpxy 等价的组播转单播 HTTP 流。
// 用法：go run main.go -m3u ../bj-unicom-iptv.m3u -port 8080 [-iface eth0]
// 编译：go build -o iptv-server.exe main.go
package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// Channel 一个频道条目
type Channel struct {
	Number int    `json:"number"`
	Name   string `json:"name"`
	Group  string `json:"group"`
	Logo   string `json:"logo"`
	ID     string `json:"id"`
	Cnt    int    `json:"cnt"`
	Addr   string `json:"addr"` //239.3.1.136:8032
	URL    string `json:"url"`  // /rtp/239.3.1.136:8032
}

var (
	m3uPath   = flag.String("m3u", "../bj-unicom-iptv.m3u", "m3u 播放列表路径")
	port      = flag.Int("port", 8080, "HTTP 监听端口")
	ifaceArg  = flag.String("iface", "", "接收组播的网卡名（留空=系统默认）")
	logoBase  = flag.String("logo", "", "台标代理前缀，例如 http://epg.51zmt.top:8000（留空=直连 m3u 里的 URL）")
	keepAudio = flag.Bool("audio", false, "保留音频轨（MP2 音频会让 MSE 浏览器黑屏；默认过滤仅视频）")
	gopAlign  = flag.Bool("gop", true, "/raw/ 从关键帧(SPS/PPS/IDR)开始推流，便于播放器硬解初始化（默认开）")
	apkDir    = flag.String("apkdir", "", "APK 下载目录（如 /sdcard/Download/bjiptv-apk）；留空则不提供 /apk/ 下载")
)

var attrRe = regexp.MustCompile(`([\w-]+)="([^"]*)"`)

func parseM3U(path string) ([]Channel, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()

	var channels []Channel
	var cur Channel
	scanner := bufio.NewScanner(f)
	scanner.Buffer(make([]byte, 64*1024), 1024*1024)
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if strings.HasPrefix(line, "#EXTINF:") {
			cur = Channel{}
			if i := strings.LastIndex(line, ","); i >= 0 {
				cur.Name = strings.TrimSpace(line[i+1:])
			}
			for _, m := range attrRe.FindAllStringSubmatch(line, -1) {
				switch m[1] {
				case "channel-number":
					cur.Number, _ = strconv.Atoi(m[2])
				case "tvg-id":
					cur.ID = m[2]
				case "tvg-logo":
					cur.Logo = m[2]
				case "group-title":
					cur.Group = m[2]
				}
			}
		} else if strings.HasPrefix(line, "rtp://") || strings.HasPrefix(line, "udp://") {
			addr := strings.TrimPrefix(strings.TrimPrefix(line, "rtp://"), "udp://")
			addr = strings.TrimSuffix(addr, "/")
			cur.Addr = addr
			cur.URL = "/rtp/" + addr
			cur.Cnt = 1
			channels = append(channels, cur)
			cur = Channel{}
		}
	}
	return channels, scanner.Err()
}

// stripRTPHead 剥掉 RTP 头（12 + 4*CC 字节），输出纯 MPEG-TS。
// udpxy 的 /rtp/ 命令就是这么干的，mpegts.js 需要纯 TS。
func stripRTPHead(p []byte) []byte {
	if len(p) <= 12 {
		return p
	}
	if p[0]&0xC0 != 0x80 { // RTP version 必须是 2
		return p
	}
	cc := int(p[0] & 0x0F)
	hlen := 12 + 4*cc
	if len(p) > hlen && p[hlen] == 0x47 { // TS 同步字节
		return p[hlen:]
	}
	return p
}

// hasGOPStart 检测一段 TS 流里是否含 H.264 SPS NAL（00 00 00 01 67 / 00 00 01 67）。
// SPS 与 PPS/IDR 同处一个 PUSI 关键帧包，看到 SPS 即视为 GOP 起点。
// 用于 /raw/ 的 GOP 对齐：从关键帧开始推，播放器硬解时能拿到完整解码参数，
// 避免系统播放器（GStreamer/UniPlayer）因首帧缺 SPS/PPS 而卡在"加载中"。
func hasGOPStart(data []byte) bool {
	if bytes.Contains(data, []byte{0x00, 0x00, 0x00, 0x01, 0x67}) {
		return true
	}
	if bytes.Contains(data, []byte{0x00, 0x00, 0x01, 0x67}) {
		return true
	}
	// H.265 频道：VPS(00 00 01 40) / SPS(42) 起点
	if bytes.Contains(data, []byte{0x00, 0x00, 0x00, 0x01, 0x40}) ||
		bytes.Contains(data, []byte{0x00, 0x00, 0x01, 0x40}) {
		return true
	}
	return false
}

//---------------------------------------------------------------------------
// TS 音频过滤：解析 PAT/PMT，丢弃 MSE 浏览器不支持的音频 PID（MP2/MP3/AC3），
// 只保留视频 + PAT/PMT + AAC。这样 mpegts.js 只需 H.264 SourceBuffer，华为/Chrome 可播。
//---------------------------------------------------------------------------

const tsPacketSize = 188

type tsAudioFilter struct {
	buf        []byte
	pmtPID     uint16
	dropPIDs   map[uint16]bool
	pmtRebuild []byte // 删掉音频 ES 后重建的 PMT section（含 188 字节补齐）
	ready      bool   // 已解析到 PMT 并重建成功
	bypass     bool   // 解析失败则透传原始流，避免永久黑屏
	pktCount   int
}

func newTSAudioFilter() *tsAudioFilter {
	return &tsAudioFilter{dropPIDs: make(map[uint16]bool)}
}

// mpegCRC32 MPEG-2 的 CRC32（poly 0x04C11DB7, init 0xffffffff, 不反射不异或）
func mpegCRC32(data []byte) uint32 {
	crc := uint32(0xFFFFFFFF)
	for _, b := range data {
		crc ^= uint32(b) << 24
		for i := 0; i < 8; i++ {
			if crc&0x80000000 != 0 {
				crc = (crc << 1) ^ 0x04C11DB7
			} else {
				crc <<= 1
			}
		}
	}
	return crc
}

// tsSectionStart 返回 TS 包内 section 的起始偏移（跳过 adaptation field + pointer_field）
func tsSectionStart(pkt []byte) int {
	pos := 4
	if (pkt[3]>>4)&0x02 != 0 { // adaptation_field_control 含 adaptation field
		if pos >= len(pkt) {
			return -1
		}
		pos += 1 + int(pkt[4])
	}
	if pos >= len(pkt) {
		return -1
	}
	pos += 1 + int(pkt[pos]) // pointer_field
	if pos >= len(pkt) {
		return -1
	}
	return pos
}

func (f *tsAudioFilter) parsePAT(pkt []byte) {
	pos := tsSectionStart(pkt)
	if pos < 0 || pos+8 > len(pkt) || pkt[pos] != 0x00 {
		return
	}
	secLen := ((int(pkt[pos+1]) & 0x0f) << 8) | int(pkt[pos+2])
	p := pos + 8
	end := pos + 3 + secLen - 4 // CRC 之前
	for p+4 <= end && p+4 <= len(pkt) {
		prog := (int(pkt[p]) << 8) | int(pkt[p+1])
		pid := ((int(pkt[p+2]) & 0x1f) << 8) | int(pkt[p+3])
		if prog != 0 && pid != 0 {
			f.pmtPID = uint16(pid)
			return
		}
		p += 4
	}
}

// unsupportedAudioType 判断 PMT stream_type 是否为 MSE 浏览器不支持的音频编码
func unsupportedAudioType(st byte) bool {
	switch st {
	case 0x03, // MPEG-1 Audio (MP1/MP2/MP3)
		0x04, // MPEG-2 Audio (MP2/MP3)
		0x11, // AC-3
		0x81, // AC-3 (private)
		0x87, // E-AC-3
		0x80, // DTS (private)
		0x8a: // DTS-HD
		return true
	}
	return false
}

func (f *tsAudioFilter) parsePMT(pkt []byte) {
	pos := tsSectionStart(pkt)
	if pos < 0 || pos+12 > len(pkt) || pkt[pos] != 0x02 {
		return
	}
	secLen := ((int(pkt[pos+1]) & 0x0f) << 8) | int(pkt[pos+2])
	pil := ((int(pkt[pos+10]) & 0x0f) << 8) | int(pkt[pos+11]) // program_info_length
	p := pos + 12 + pil
	end := pos + 3 + secLen - 4 // 指向 CRC 起始

	// 遍历 ES 循环：记录要丢弃的音频 PID，同时保留非音频条目用于重建
	keptES := make([]byte, 0, secLen)
	foundAudio := false
	for p+5 <= end && p+5 <= len(pkt) {
		st := pkt[p]
		esPID := ((int(pkt[p+1]) & 0x1f) << 8) | int(pkt[p+2])
		esInfoLen := ((int(pkt[p+3]) & 0x0f) << 8) | int(pkt[p+4])
		esLen := 5 + esInfoLen
		if p+esLen > end {
			break
		}
		if unsupportedAudioType(st) {
			f.dropPIDs[uint16(esPID)] = true
			foundAudio = true
		} else {
			keptES = append(keptES, pkt[p:p+esLen]...)
		}
		p += esLen
	}
	if !foundAudio {
		return // 没有需要过滤的音频（可能全是视频/AAC），原样透传
	}

	// 重建 PMT section：table_id + 固定头(8字节) + PCR/PID信息(4字节) + program_info + 保留的 ES
	section := make([]byte, 0, pos+3+len(keptES)+4)
	section = append(section, pkt[pos:pos+3]...)         // table_id + section_length(占位)
	section = append(section, pkt[pos+3:pos+12]...)      // prog_number, version, sec_num, last_sec, PCR_PID, prog_info_len
	section = append(section, pkt[pos+12:pos+12+pil]...) // program_info
	section = append(section, keptES...)                 // 仅保留视频/其他 ES
	newSecLen := len(section) - 3 + 4                    // section_length = 之后字节数(含CRC)
	section[1] = 0xb0 | byte((newSecLen>>8)&0x0f)        // section_syntax_indicator=1
	section[2] = byte(newSecLen & 0xff)
	crc := mpegCRC32(section) // 不含 CRC 的部分
	section = append(section, byte(crc>>24), byte(crc>>16), byte(crc>>8), byte(crc))

	// 造一个完整的 188 字节 TS 包：原头部(4B) + pointer_field(0) + 新section + 0xff 填充
	out := make([]byte, tsPacketSize)
	for i := range out {
		out[i] = 0xff
	}
	copy(out[:4], pkt[:4])
	payloadPos := 4
	if (pkt[3]>>4)&0x02 != 0 {
		payloadPos = 5 + int(pkt[4]) // 有 adaptation field
	}
	out[payloadPos] = 0x00 // pointer_field
	copy(out[payloadPos+1:], section)
	first := !f.ready
	f.pmtRebuild = out
	f.ready = true
	if first {
		log.Printf("[tsfilter] 已重建 PMT：丢弃音频 PID %v，重算 CRC=%08x", f.dropPIDs, crc)
	}
}

// packets 按 188 字节 TS 包处理；emit=true 时输出保留的包（PMT 用重建版，音频包丢弃）
func (f *tsAudioFilter) packets(data []byte, emit bool) []byte {
	var out []byte
	for i := 0; i+tsPacketSize <= len(data); i += tsPacketSize {
		pkt := data[i : i+tsPacketSize]
		if pkt[0] != 0x47 {
			continue
		}
		pid := ((uint16(pkt[1]) & 0x1f) << 8) | uint16(pkt[2])
		pusi := pkt[1]&0x40 != 0
		if pid == 0 && pusi {
			f.parsePAT(pkt)
		} else if f.pmtPID != 0 && pid == f.pmtPID && pusi {
			f.parsePMT(pkt)
		}
		if !emit {
			continue
		}
		if f.ready && f.pmtPID != 0 && pid == f.pmtPID && f.pmtRebuild != nil {
			out = append(out, f.pmtRebuild...) // 替换成删掉音频的 PMT
		} else if !(f.ready && f.dropPIDs[pid]) {
			out = append(out, pkt...)
		}
	}
	return out
}

func (f *tsAudioFilter) process(in []byte) []byte {
	f.buf = append(f.buf, in...)
	n := len(f.buf) / tsPacketSize
	if n == 0 {
		return nil
	}
	data := f.buf[:n*tsPacketSize]
	f.buf = append([]byte(nil), f.buf[n*tsPacketSize:]...)

	if f.bypass {
		return data
	}
	if !f.ready {
		// PMT 通常每 ~100ms 出现一次；每个 UDP 包约 7 个 TS 包，放宽到 2000 包足以等到
		f.packets(data, false)
		f.pktCount += n
		if !f.ready {
			if f.pktCount > 2000 {
				log.Printf("[tsfilter] PMT 未解析（已 %d 包），透传原始流", f.pktCount)
				f.bypass = true
				return data
			}
			return nil // 解析完成前不输出，避免音频包先到达浏览器
		}
		return f.packets(data, true)
	}
	return f.packets(data, true)
}

func streamHandler(w http.ResponseWriter, r *http.Request) {
	// /rtp/ 与 /udp/ = 仅视频（网页用）；/raw/ = 原始完整流（VLC/播放器用）
	addr := r.URL.Path
	rawStream := strings.HasPrefix(addr, "/raw/") // 仅 /raw/ 做 GOP 对齐
	filterAudio := false
	switch {
	case strings.HasPrefix(addr, "/raw/"):
		addr = strings.TrimPrefix(addr, "/raw/")
		filterAudio = false
	case strings.HasPrefix(addr, "/rtp/"):
		addr = strings.TrimPrefix(addr, "/rtp/")
		filterAudio = !*keepAudio
	case strings.HasPrefix(addr, "/udp/"):
		addr = strings.TrimPrefix(addr, "/udp/")
		filterAudio = !*keepAudio
	}
	addr = strings.TrimSuffix(addr, "/")
	udpAddr, err := net.ResolveUDPAddr("udp4", addr)
	if err != nil || udpAddr.IP == nil || udpAddr.IP.To4() == nil || !udpAddr.IP.IsMulticast() {
		http.Error(w, "invalid multicast address: "+addr, http.StatusBadRequest)
		return
	}

	var iface *net.Interface
	if *ifaceArg != "" {
		iface, err = net.InterfaceByName(*ifaceArg)
		if err != nil {
			http.Error(w, "bad interface: "+err.Error(), http.StatusBadRequest)
			return
		}
	}

	conn, err := net.ListenMulticastUDP("udp4", iface, udpAddr)
	if err != nil {
		http.Error(w, "join multicast failed: "+err.Error(), http.StatusInternalServerError)
		return
	}
	defer conn.Close()
	_ = conn.SetReadBuffer(1 << 20)
	log.Printf("[join] %s iface=%v from %s audioFilter=%v", addr, *ifaceArg, r.RemoteAddr, filterAudio)

	w.Header().Set("Content-Type", "video/mp2t")
	w.Header().Set("Cache-Control", "no-cache, no-store")
	w.Header().Set("Access-Control-Allow-Origin", "*")
	w.WriteHeader(http.StatusOK)
	flusher, _ := w.(http.Flusher)

	filter := newTSAudioFilter()
	buf := make([]byte, 65535)
	deadline := time.Now().Add(5 * time.Minute) //链路空闲超时，触发重新加组
	gopAligned := !*gopAlign || !rawStream      // 网页 /rtp/ 不对齐；/raw/ 且开启时等 GOP
	waited := 0
	alignStart := time.Now()
	for {
		select {
		case <-r.Context().Done():
			log.Printf("[leave] %s from %s", addr, r.RemoteAddr)
			return
		default:
		}
		_ = conn.SetReadDeadline(deadline)
		n, _, err := conn.ReadFromUDP(buf)
		if err != nil {
			if ne, ok := err.(net.Error); ok && ne.Timeout() {
				//重新加入组播组（应对运营商周期性踢组）
				conn.Close()
				conn, err = net.ListenMulticastUDP("udp4", iface, udpAddr)
				if err != nil {
					log.Printf("[rejoin failed] %s: %v", addr, err)
					return
				}
				_ = conn.SetReadBuffer(1 << 20)
				deadline = time.Now().Add(5 * time.Minute)
				log.Printf("[rejoin] %s", addr)
				continue
			}
			log.Printf("[read] %s: %v", addr, err)
			return
		}
		payload := stripRTPHead(buf[:n])
		if filterAudio {
			payload = filter.process(payload)
			if len(payload) == 0 {
				continue
			}
		}
		// GOP 对齐：/raw/ 时先丢包，直到遇到含 SPS/PPS/IDR 的关键帧包再开始推，
		// 让播放器硬解一开始就有完整解码参数（系统播放器缺 SPS/PPS 会卡"加载中"）。
		// 用"等待时长"而非"包数"做超时：GOP 间隔随码率变化（实测一个 GOP 约 5850 个
		// TS 包，包数超时 200 会在遇到 SPS 前就放行，导致对齐失效）。GOP 每秒重复，
		// 1.2 秒内必遇 SPS；超时则放行，避免个别频道无 SPS 时永久黑屏，同时压低换台延迟。
		if !gopAligned {
			waited++
			if hasGOPStart(payload) || time.Since(alignStart) > 1200*time.Millisecond {
				gopAligned = true
				log.Printf("[gop-align] %s aligned after %d packets / %v (sps=%v)",
					addr, waited, time.Since(alignStart), hasGOPStart(payload))
			} else {
				continue
			}
		}
		if _, err := w.Write(payload); err != nil {
			log.Printf("[write] %s: %v", addr, err)
			return
		}
		if flusher != nil {
			flusher.Flush()
		}
	}
}

func main() {
	flag.Parse()
	channels, err := parseM3U(*m3uPath)
	if err != nil {
		log.Fatalf("读取 m3u 失败: %v", err)
	}
	log.Printf("已加载 %d 个频道，来自 %s", len(channels), *m3uPath)

	mux := http.NewServeMux()
	mux.HandleFunc("/api/channels", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.Header().Set("Access-Control-Allow-Origin", "*")
		b, _ := json.Marshal(channels)
		_, _ = w.Write(b)
	})
	mux.HandleFunc("/api/ping", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_, _ = fmt.Fprintf(w, `{"ok":true,"channels":%d,"audioFilter":%v}`, len(channels), !*keepAudio)
	})
	mux.HandleFunc("/status", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		fmt.Fprintf(w, "IPTV Web Server\nchannels=%d\naudioFilter=%v (use -audio to keep MP2 audio)\nstreams: /rtp/<ip>:<port> (video only), /raw/<ip>:<port> (full)\napkDir=%q (/apk/<name>.apk)\n", len(channels), !*keepAudio, *apkDir)
	})
	mux.HandleFunc("/rtp/", streamHandler)
	mux.HandleFunc("/udp/", streamHandler)
	mux.HandleFunc("/raw/", streamHandler)
	// APK 下载：从外部公共目录提供（只服务 .apk 单文件，不列目录、防穿越）。
	// 这样换 APK 只需覆盖公共目录里的文件，服务端无需重编译/重启。
	if *apkDir != "" {
		if abs, e := filepath.Abs(*apkDir); e == nil {
			*apkDir = abs
		}
		log.Printf("APK 下载已启用: /apk/ -> %s", *apkDir)
		mux.HandleFunc("/apk/", func(w http.ResponseWriter, r *http.Request) {
			name := path.Base(strings.TrimPrefix(r.URL.Path, "/apk/"))
			if name == "." || name == "/" || !strings.HasSuffix(strings.ToLower(name), ".apk") {
				http.NotFound(w, r)
				return
			}
			f := filepath.Join(*apkDir, name)
			if fi, err := os.Stat(f); err != nil || fi.IsDir() {
				http.NotFound(w, r)
				return
			}
			// 直接读文件写响应（不用 ServeFile 的 Last-Modified/304 逻辑）：
			// 盒子系统时间未同步（mtime 显示 2015 年），且换 APK 后必须立即下载到新文件，
			// 所以禁用一切缓存协商，每次都实打实返回磁盘最新内容。
			data, err := os.ReadFile(f)
			if err != nil {
				http.Error(w, "read apk failed: "+err.Error(), http.StatusInternalServerError)
				return
			}
			w.Header().Set("Content-Type", "application/vnd.android.package-archive")
			w.Header().Set("Content-Disposition", "attachment; filename=\""+name+"\"")
			w.Header().Set("Content-Length", strconv.Itoa(len(data)))
			w.Header().Set("Cache-Control", "no-store, no-cache, must-revalidate")
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write(data)
		})
	}
	mux.Handle("/", http.FileServer(http.Dir("web")))

	addr := fmt.Sprintf("0.0.0.0:%d", *port)
	log.Printf("网页播放服务器已启动: http://<本机IP>:%d  (本机 http://localhost:%d)  audioFilter=%v", *port, *port, !*keepAudio)
	if err := http.ListenAndServe(addr, mux); err != nil {
		log.Fatal(err)
	}
}
