package com.yjx.launcher.auth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.yjx.launcher.AppPaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 离线账号历史：记录用过的所有离线用户名，存在
 * {@code ~/.nullpointer/offline-accounts.json}。
 *
 * <p>为什么需要它：离线 UUID 是按名字算出来的（{@link AccountInfo#offlineUuid(String)}，
 * 等同于 {@code UUID.nameUUIDFromBytes("OfflinePlayer:"+name)}），所以<b>改名等于换了
 * 一个玩家身份</b>——原来名字下的物品栏、位置、成就都留在那个 UUID 上。名字一旦忘了，
 * 那个身份就再也回不去了；留着这份历史，用户随时能切回用过的名字。</p>
 *
 * <p>落盘结构：</p>
 * <pre>{@code
 * {"accounts":[{"name":"YJX","uuid":"...","lastUsedAt":1700000000000}]}
 * </pre>
 *
 * <p>写入是「先写 .tmp 再 move」的原子替换（和 {@link AccountStore} 一致），
 * 中途断电最多丢这一次更新，不会把文件写坏。上限 {@value #MAX_ENTRIES} 条，
 * 超出丢掉最久没用过的。读取时 {@code uuid} 一律按名字重算，所以即使文件里的
 * uuid 被手改/写坏也不会导致切换后进错身份。</p>
 *
 * <p>本类无状态（每次操作都重新读文件），UI 直接 {@code new} 一个用即可；
 * 方法都是 {@code synchronized}，多个界面同时记录也不会互相踩。</p>
 */
public final class OfflineAccountHistory {

    /** 最多保留多少条历史（超出丢最老的）。 */
    public static final int MAX_ENTRIES = 20;

    private static final String FILE_NAME = "offline-accounts.json";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** 一条离线账号历史。 */
    public record OfflineAccount(String name, String uuid, long lastUsedAt) {
    }

    /** 落盘结构（只为了生成 {@code {"accounts":[...]}} 这一层）。 */
    private record Store(List<OfflineAccount> accounts) {
    }

    /** 历史文件路径：{@code ~/.nullpointer/offline-accounts.json}。 */
    public static Path storePath() {
        return AppPaths.configDir().resolve(FILE_NAME);
    }

    /** 按最后使用时间倒序返回全部历史（文件不存在 / 损坏时返回空列表）。 */
    public synchronized List<OfflineAccount> list() {
        List<OfflineAccount> entries = read();
        sortNewestFirst(entries);
        return List.copyOf(entries);
    }

    /** 记录一次使用（同名更新 lastUsedAt 与 uuid，没有就新增）。 */
    public OfflineAccount touch(String name) {
        return touch(name, System.currentTimeMillis());
    }

    /**
     * 记录一次使用，并指定时间戳（迁移旧配置 / 预览脚本造历史用）。
     *
     * @param lastUsedAt 毫秒时间戳，&lt;= 0 时取当前时间
     * @return 写进去的那条记录；名字为空时返回 null（不写盘）
     */
    public synchronized OfflineAccount touch(String name, long lastUsedAt) {
        String clean = normalize(name);
        if (clean == null) {
            return null;
        }
        long at = lastUsedAt > 0 ? lastUsedAt : System.currentTimeMillis();
        OfflineAccount entry = new OfflineAccount(clean, AccountInfo.offlineUuid(clean), at);

        List<OfflineAccount> entries = read();
        entries.removeIf(e -> e.name().equals(clean));
        entries.add(entry);
        sortNewestFirst(entries);
        if (entries.size() > MAX_ENTRIES) {
            entries = new ArrayList<>(entries.subList(0, MAX_ENTRIES));
        }
        write(entries);
        return entry;
    }

    /** 删掉一条历史（名字不存在返回 false）。 */
    public synchronized boolean remove(String name) {
        String clean = normalize(name);
        if (clean == null) {
            return false;
        }
        List<OfflineAccount> entries = read();
        boolean removed = entries.removeIf(e -> e.name().equals(clean));
        if (removed) {
            write(entries);
        }
        return removed;
    }

    /** 清空历史（删文件；不会碰 launcher.properties 里的 offlineUsername）。 */
    public synchronized void clear() {
        Path path = storePath();
        try {
            Files.deleteIfExists(path);
            Files.deleteIfExists(path.resolveSibling(FILE_NAME + ".tmp"));
        } catch (IOException ignored) {
            // 删不掉只影响下次读取，读出来的旧内容用户还能自己删
        }
    }

    // ===== 读写 =====

    private static List<OfflineAccount> read() {
        Path path = storePath();
        if (!Files.isRegularFile(path)) {
            return new ArrayList<>();
        }
        Map<String, OfflineAccount> byName = new LinkedHashMap<>();
        try {
            Store store = GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), Store.class);
            if (store != null && store.accounts() != null) {
                for (OfflineAccount raw : store.accounts()) {
                    if (raw == null) {
                        continue;
                    }
                    String name = normalize(raw.name());
                    if (name == null) {
                        continue;
                    }
                    // uuid 按名字重算：离线 UUID 是名字的纯函数，文件里的值只当参考
                    OfflineAccount entry = new OfflineAccount(name, AccountInfo.offlineUuid(name),
                            raw.lastUsedAt());
                    OfflineAccount old = byName.get(name);
                    if (old == null || old.lastUsedAt() <= entry.lastUsedAt()) {
                        byName.put(name, entry);
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // 文件损坏当作空历史，下次记录会覆盖它
        }
        return new ArrayList<>(byName.values());
    }

    private static void write(List<OfflineAccount> entries) {
        Path path = storePath();
        try {
            Files.createDirectories(path.getParent());
            Path tmp = path.resolveSibling(FILE_NAME + ".tmp");
            Files.writeString(tmp, GSON.toJson(new Store(entries)), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException ignored) {
            // 写不进去只影响下次启动能看到的历史，当前会话照常工作
        }
    }

    private static void sortNewestFirst(List<OfflineAccount> entries) {
        entries.sort(Comparator.comparingLong(OfflineAccount::lastUsedAt).reversed());
    }

    private static String normalize(String name) {
        if (name == null) {
            return null;
        }
        String clean = name.strip();
        return clean.isEmpty() ? null : clean;
    }
}
