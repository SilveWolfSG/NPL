package com.yjx.launcher.model;

import java.util.Map;

/** assets/indexes/{id}.json 的结构。 */
public class AssetIndex {

    public Map<String, AssetObject> objects;

    public static class AssetObject {
        /** 相对路径 "{hash前2位}/{hash}" */
        public String hash;
        public long size;
    }
}
