package com.yjx.launcher.model;

import com.google.gson.JsonElement;
import com.google.gson.annotations.SerializedName;

import java.util.List;

/**
 * 与官方 version JSON 一一对应的数据结构，字段名保持与 JSON 一致。
 */
public class VersionJson {

    public String id;
    public String type;
    public String mainClass;
    public String assets;
    public String clientVersion;

    @SerializedName("minimumLauncherVersion")
    public int minimumLauncherVersion;

    public String releaseTime;
    public String time;

    public AssetIndexInfo assetIndex;
    public JavaVersionInfo javaVersion;
    public Downloads downloads;
    public List<Library> libraries;
    public Arguments arguments;
    public Logging logging;

    /**
     * 1.12.2 及更早版本的启动参数：空格分隔的字符串（{@code --username ${auth_player_name} ...}）。
     * 新版 JSON 改用 {@code arguments.game} 数组，老版本只有这个字段。
     */
    public String minecraftArguments;

    /** 合并后的版本通常为 null；若存在则需先合并父版本。 */
    public String inheritsFrom;

    public static class AssetIndexInfo {
        public String id;
        public String sha1;
        /** 文件大小；JSON 缺少该字段时为 -1（未知），显式 0 才是明确零字节。 */
        public long size = -1;
        public long totalSize;
        public String url;
    }

    public static class JavaVersionInfo {
        public String component;
        public int majorVersion;
    }

    public static class Downloads {
        public Library.Artifact client;
        public Library.Artifact server;
        public Library.Artifact client_mappings;
        public Library.Artifact server_mappings;
    }

    public static class Logging {
        public LoggingClient client;

        public static class LoggingClient {
            public String argument;
            public LoggingFile file;
            public String type;
        }

        public static class LoggingFile {
            public String id;
            public String sha1;
            /** 文件大小；JSON 缺少该字段时为 -1（未知），显式 0 才是明确零字节。 */
            public long size = -1;
            public String url;
        }
    }

    /**
     * arguments.game / arguments.jvm 是 "字符串 + {rules,value}" 的混合数组，
     * 保留为 JsonElement 交由 ArgumentResolver 判定。
     */
    public static class Arguments {
        public List<JsonElement> game;
        public List<JsonElement> jvm;

        @SerializedName("default-user-jvm")
        public List<JsonElement> defaultUserJvm;
    }
}
