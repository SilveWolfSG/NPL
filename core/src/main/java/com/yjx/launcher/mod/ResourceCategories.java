package com.yjx.launcher.mod;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 五类资源的分类表，数据来自 PCL2 的下拉框定义
 * （{@code PageDownloadMod.xaml} / {@code PageDownloadPack.xaml} /
 * {@code PageDownloadResourcePack.xaml} / {@code PageDownloadShader.xaml} /
 * {@code PageDownloadDataPack.xaml}，即 {@code Tag="CF分类ID/Modrinth slug"} 那条）。
 *
 * <p>「全部」不在这张表里，用 {@code null} 表示不限分类。</p>
 *
 * <p>注意：同样的中文标签在不同大类下可能是不同分类（例如「科技」在 Mod 是
 * CF 412、在整合包是 4472、在数据包是 6951），所以查询时要以
 * {@link ResourceType} + {@link #byLabel} 一起定位。</p>
 */
public final class ResourceCategories {

    private ResourceCategories() {
    }

    private static ResourceCategory c(String label, Integer cfId, String slug) {
        return new ResourceCategory(label, cfId, slug);
    }

    // ===== Mod（PCL Mod 页共 27 项：含「全部」；下面是 26 个真实分类） =====

    private static final List<ResourceCategory> MOD = List.of(
            c("世界元素", 406, "worldgen"),
            c("生物群系", 407, null),
            c("维度", 410, null),
            c("矿物与资源", 408, null),
            c("天然结构", 409, null),
            c("科技", 412, "technology"),
            c("管道与物流", 415, null),
            c("自动化", 4843, null),
            c("能源", 417, null),
            c("红石", 4558, null),
            c("食物与烹饪", 436, "food"),
            c("农业", 416, null),
            c("游戏机制", null, "game-mechanics"),
            c("运输", 414, "transportation"),
            c("仓储", 420, "storage"),
            c("魔法", 419, "magic"),
            c("冒险", 422, "adventure"),
            c("装饰", 424, "decoration"),
            c("生物", 411, "mobs"),
            c("实用", 5191, "utility"),
            c("装备与工具", 434, "equipment"),
            c("创造模式", 9026, null),
            c("性能优化", 6814, "optimization"),
            c("信息显示", 423, null),
            c("服务器", 435, "social"),
            c("支持库", 421, "library")
    );

    // ===== 整合包（PCL 整合包页 18 项） =====

    private static final List<ResourceCategory> MODPACK = List.of(
            c("多人", 4484, null),
            c("性能优化", null, "optimization"),
            c("硬核", 4479, "challenging"),
            c("战斗", 4483, "combat"),
            c("任务", 4478, "quests"),
            c("科技", 4472, "technology"),
            c("魔法", 4473, "magic"),
            c("冒险", 4475, "adventure"),
            c("水槽包", null, "kitchen-sink"),
            c("探索", 4476, null),
            c("小游戏", 4477, null),
            c("科幻", 4474, null),
            c("空岛", 4736, null),
            c("原版改良", 5128, null),
            c("FTB", 4487, null),
            c("基于地图", 4480, null),
            c("轻量整合", 4481, "lightweight"),
            c("大型整合", 4482, null)
    );

    // ===== 资源包（PCL 资源包页：风格 / 特性 / 分辨率 三组） =====

    private static final List<ResourceCategory> RESOURCE_PACK = List.of(
            // 风格
            c("原版风", 403, "vanilla-like"),
            c("写实风", 400, "realistic"),
            c("现代风", 401, null),
            c("中世纪", 402, null),
            c("蒸汽朋克", 399, null),
            c("主题化", null, "themed"),
            c("简洁", null, "simplistic"),
            c("装饰", null, "decoration"),
            c("战斗", null, "combat"),
            c("实用", null, "utility"),
            c("改良", null, "tweaks"),
            c("鬼畜", null, "cursed"),
            // 特性
            c("含实体", null, "entities"),
            c("含声音", null, "audio"),
            c("含字体", 5244, "fonts"),
            c("含模型", null, "models"),
            c("含语言", null, "locale"),
            c("含 UI", null, "gui"),
            c("核心着色器", null, "core-shaders"),
            c("动态效果", 404, null),
            c("兼容 Mod", 4465, "modded"),
            // 分辨率
            c("8x 或更低", null, "8x-"),
            c("16x", 393, "16x"),
            c("32x", 394, "32x"),
            c("48x", null, "48x"),
            c("64x", 395, "64x"),
            c("128x", 396, "128x"),
            c("256x", 397, "256x"),
            c("512x 或更高", 398, "512x+")
    );

    // ===== 光影（PCL 光影页：风格 / 特性 / 性能负荷 / 加载器） =====

    private static final List<ResourceCategory> SHADER = List.of(
            // 风格
            c("原版风", 6555, "vanilla-like"),
            c("幻想风", 6554, "fantasy"),
            c("写实风", 6553, "realistic"),
            c("半写实风", null, "semi-realistic"),
            c("卡通风", null, "cartoon"),
            // 特性
            c("彩色光照", null, "colored-lighting"),
            c("路径追踪", null, "path-tracing"),
            c("PBR", null, "pbr"),
            c("反射", null, "reflections"),
            // 性能负荷
            c("极低", null, "potato"),
            c("低", null, "low"),
            c("中", null, "medium"),
            c("高", null, "high"),
            // 加载器
            c("原版可用", null, "vanilla"),
            c("Iris", null, "iris"),
            c("OptiFine", null, "optifine")
    );

    // ===== 数据包（PCL 数据包页 16 项） =====

    private static final List<ResourceCategory> DATA_PACK = List.of(
            c("世界元素", null, "worldgen"),
            c("科技", 6951, "technology"),
            c("游戏机制", null, "game-mechanics"),
            c("运输", null, "transportation"),
            c("仓储", null, "storage"),
            c("魔法", 6952, "magic"),
            c("冒险", 6948, "adventure"),
            c("幻想", 6949, null),
            c("装饰", null, "decoration"),
            c("生物", null, "mobs"),
            c("实用", 6953, "utility"),
            c("装备与工具", null, "equipment"),
            c("性能优化", null, "optimization"),
            c("服务器", null, "social"),
            c("支持库", 6950, "library"),
            c("Mod 相关", 6946, null)
    );

    private static final Map<ResourceType, List<ResourceCategory>> TABLE;

    /** 反查：分类 → 所属大类。重复项按枚举顺序取第一个。 */
    private static final Map<ResourceCategory, ResourceType> OWNER;

    static {
        Map<ResourceType, List<ResourceCategory>> t = new EnumMap<>(ResourceType.class);
        t.put(ResourceType.MOD, MOD);
        t.put(ResourceType.MODPACK, MODPACK);
        t.put(ResourceType.RESOURCE_PACK, RESOURCE_PACK);
        t.put(ResourceType.SHADER, SHADER);
        t.put(ResourceType.DATA_PACK, DATA_PACK);
        TABLE = Collections.unmodifiableMap(t);

        Map<ResourceCategory, ResourceType> owner = new LinkedHashMap<>();
        // 顺手做个重名检查：同名不同 id 是正常的（不同大类下是不同分类），
        // 但同一个 ResourceCategory 值出现在两个大类里会反查歧义，这里只保留首个。
        for (Map.Entry<ResourceType, List<ResourceCategory>> e : t.entrySet()) {
            for (ResourceCategory cat : e.getValue()) {
                owner.putIfAbsent(cat, e.getKey());
            }
        }
        OWNER = Collections.unmodifiableMap(owner);
    }

    /** 某个大类的全部分类（顺序与 PCL 下拉框一致）。 */
    public static List<ResourceCategory> of(ResourceType type) {
        List<ResourceCategory> list = TABLE.get(type == null ? ResourceType.MOD : type);
        return list == null ? List.of() : list;
    }

    public static List<ResourceCategory> mod() {
        return MOD;
    }

    public static List<ResourceCategory> modpack() {
        return MODPACK;
    }

    public static List<ResourceCategory> resourcePack() {
        return RESOURCE_PACK;
    }

    public static List<ResourceCategory> shader() {
        return SHADER;
    }

    public static List<ResourceCategory> dataPack() {
        return DATA_PACK;
    }

    /**
     * 反查分类所属大类。
     *
     * <p>少数分类在两边的 CF id 和 Modrinth slug 都为空（例如「性能优化」在整合包与
     * 数据包里是同一种表达），这种重名会返回枚举顺序靠前的大类（MOD 优先）。
     * 因此 UI 侧真正查库时应当显式带上 {@link ResourceType}，这个方法只做兜底。</p>
     */
    public static ResourceType typeOf(ResourceCategory category) {
        return category == null ? null : OWNER.get(category);
    }

    /** 按中文标签在指定大类里找分类；找不到返回 null（即"全部"）。 */
    public static ResourceCategory byLabel(ResourceType type, String label) {
        if (label == null || label.isBlank()) {
            return null;
        }
        String want = label.trim();
        for (ResourceCategory cat : of(type)) {
            if (cat.label().equals(want)) {
                return cat;
            }
        }
        return null;
    }

    /** 某个大类全部标签，方便 CLI/UI 打提示。 */
    public static List<String> labels(ResourceType type) {
        List<String> out = new ArrayList<>();
        for (ResourceCategory cat : of(type)) {
            out.add(cat.label());
        }
        return out;
    }

    /** 全表（大类 → 分类列表），只读。 */
    public static Map<ResourceType, List<ResourceCategory>> all() {
        return TABLE;
    }
}
