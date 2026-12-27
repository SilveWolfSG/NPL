package com.yjx.launcher.model;

import java.util.Map;

/** assets/indexes/{id}.json 的结构。 */
public class AssetIndex {

    public Map<String, AssetObject> objects;

    public static class AssetObject {
        /** 相对路径 "{hash前2位}/{hash}" */
        public String hash;
        /** 文件大小；索引里缺少该字段时为 -1（未知），显式 0 才是明确零字节。 */
        public long size = -1;
    }
}
