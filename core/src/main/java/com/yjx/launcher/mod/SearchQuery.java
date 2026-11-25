package com.yjx.launcher.mod;

import com.yjx.launcher.loader.LoaderType;

import java.util.Set;

/**
 * 资源搜索条件（五维筛选：名称 / 版本 / 加载器 / 来源 / 类型）。
 *
 * @param query     名称关键词，null 或空表示不限
 * @param mcVersion MC 版本（如 1.20.1），null 表示全部
 * @param loaders   加载器集合，空集合表示任意
 * @param category  类型分类，null 表示全部
 * @param useCurseForge 是否查 CurseForge
 * @param useModrinth   是否查 Modrinth
 * @param offset    分页偏移
 * @param limit     每页数量
 */
public record SearchQuery(String query,
                          String mcVersion,
                          Set<LoaderType> loaders,
                          ResourceCategory category,
                          boolean useCurseForge,
                          boolean useModrinth,
                          int offset,
                          int limit) {

    public SearchQuery {
        loaders = loaders == null ? Set.of() : Set.copyOf(loaders);
        limit = limit <= 0 ? 20 : Math.min(limit, 100);
        offset = Math.max(0, offset);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String query = "";
        private String mcVersion;
        private Set<LoaderType> loaders = Set.of();
        private ResourceCategory category;
        private boolean useCurseForge = true;
        private boolean useModrinth = true;
        private int offset;
        private int limit = 20;

        public Builder query(String v) {
            this.query = v == null ? "" : v;
            return this;
        }

        public Builder mcVersion(String v) {
            this.mcVersion = v;
            return this;
        }

        public Builder loaders(Set<LoaderType> v) {
            this.loaders = v == null ? Set.of() : v;
            return this;
        }

        public Builder category(ResourceCategory v) {
            this.category = v;
            return this;
        }

        public Builder sources(boolean curseForge, boolean modrinth) {
            this.useCurseForge = curseForge;
            this.useModrinth = modrinth;
            return this;
        }

        public Builder page(int offset, int limit) {
            this.offset = offset;
            this.limit = limit;
            return this;
        }

        public SearchQuery build() {
            return new SearchQuery(query, mcVersion, loaders, category,
                    useCurseForge, useModrinth, offset, limit);
        }
    }
}
