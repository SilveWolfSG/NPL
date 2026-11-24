package com.yjx.launcher.model;

import java.util.List;
import java.util.Map;

/** version_manifest_v2.json 的结构。 */
public class VersionManifest {

    public Latest latest;
    public List<Entry> versions;

    public static class Latest {
        public String release;
        public String snapshot;
    }

    public static class Entry {
        public String id;
        public String type;
        public String url;
        public String time;
        public String releaseTime;
        public String sha1;
        /** 新版 manifest 带回滚等级（数字，非布尔） */
        public int complianceLevel;
    }

    /** 按 id 精确查找版本；找不到返回 null。 */
    public Entry find(String id) {
        if (versions == null || id == null) {
            return null;
        }
        for (Entry e : versions) {
            if (id.equalsIgnoreCase(e.id)) {
                return e;
            }
        }
        return null;
    }

    public Map<String, Object> debugSummary() {
        return Map.of(
                "total", String.valueOf(versions == null ? 0 : versions.size()),
                "latestRelease", latest == null ? "?" : String.valueOf(latest.release)
        );
    }
}
