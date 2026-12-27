package com.yjx.launcher.model;

import java.util.List;
import java.util.Map;

/** 一条 library 依赖（maven 坐标 + 下载信息 + 平台规则）。 */
public class Library {

    /** maven 坐标，如 com.google.code.gson:gson:2.14.0 */
    public String name;

    /** 某些加载器（Fabric）只给 maven 仓库根地址，配合 name 自行拼下载地址 */
    public String url;

    /** 平台规则；为空表示全平台可用。 */
    public List<Rule> rules;

    public LibraryDownloads downloads;

    /** 旧版本（<=1.18）的 natives 说明，形如 {"windows": "natives-windows"} */
    public Map<String, String> natives;

    /** 旧版本解压排除规则，形如 {"exclude": ["META-INF/"]} */
    public Extract extract;

    public static class LibraryDownloads {
        public Artifact artifact;
        /** 旧版本 natives 分类器，key 如 natives-windows */
        public Map<String, Artifact> classifiers;
    }

    public static class Artifact {
        public String path;
        public String sha1;
        /**
         * 文件大小（字节）。JSON 缺少该字段或由 Maven 坐标拼出来时保持 -1 表示未知，
         * 只有显式写了 {@code "size":0} 才是明确的零字节文件。
         */
        public long size = -1;
        public String url;
    }

    public static class Extract {
        public List<String> exclude;
    }
}
