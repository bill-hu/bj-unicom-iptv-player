package com.bjiptv.app;

/** 频道数据模型，对应服务器 /api/channels 的字段 */
public class Channel {
    public int number;
    public String name;
    public String group;
    public String logo;
    public String id;
    public int cnt;
    public String addr;
    public String url;

    /** 是否为标清（用于宽高比 4:3 判断） */
    public boolean isSD() {
        return (name != null && name.contains("标清")) ||
               (group != null && group.contains("标清"));
    }

    /** 是否为 4K */
    public boolean is4K() {
        return (name != null && name.contains("4K")) ||
               (group != null && group.contains("4K"));
    }

    /** 是否为隔行扫描（1080i 或标清）——此类频道运动画面需去隔行消除梳齿/拖影 */
    public boolean isInterlaced() {
        return (name != null && (name.contains("1080i") || name.contains("标清")));
    }

    /** 从显示名里提取画质标签，如 [高清][1080i] */
    public String qualityTag() {
        if (is4K()) return "4K";
        if (isSD()) return "标清";
        if (name != null && name.contains("1080i")) return "1080i";
        if (name != null && name.contains("1080p")) return "1080p";
        return "高清";
    }

    @Override
    public String toString() {
        return name;
    }
}
