package com.yjx.launcher.net;

import com.yjx.launcher.net.DownloadSource.Mode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadSourceTest {

    private static final String MIRROR = DownloadSource.MOJANG_DEFAULT_MIRROR;
    private static final String MOD_MIRROR = DownloadSource.MOD_DEFAULT_MIRROR;

    @BeforeEach
    @AfterEach
    void resetConfig() {
        DownloadSource.setMojangMode(Mode.AUTO);
        DownloadSource.setMojangCustomBase("");
        DownloadSource.setModMode(Mode.AUTO);
        DownloadSource.setModCustomBase("");
    }

    // ===== 配置 / 模式 =====

    @Test
    void modeKeyParsingIsLenientAndRoundTrips() {
        assertEquals(Mode.AUTO, Mode.ofKey(null));
        assertEquals(Mode.AUTO, Mode.ofKey(""));
        assertEquals(Mode.AUTO, Mode.ofKey("   "));
        assertEquals(Mode.AUTO, Mode.ofKey("bogus"));
        assertEquals(Mode.AUTO, Mode.ofKey("auto"));
        assertEquals(Mode.OFFICIAL, Mode.ofKey("official"));
        assertEquals(Mode.OFFICIAL, Mode.ofKey("  OFFICIAL  "));
        assertEquals(Mode.CUSTOM, Mode.ofKey("custom"));
        assertEquals(Mode.CUSTOM, Mode.ofKey("Custom"));

        for (Mode mode : Mode.values()) {
            assertEquals(mode, Mode.ofKey(mode.key()), "key() 应能还原模式");
            assertEquals(mode.displayName(), mode.toString());
        }
        assertEquals("auto", Mode.AUTO.key());
        assertEquals("official", Mode.OFFICIAL.key());
        assertEquals("custom", Mode.CUSTOM.key());
        assertTrue(Mode.AUTO.displayName().contains("自动"));
        assertTrue(Mode.OFFICIAL.displayName().contains("官方"));
        assertTrue(Mode.CUSTOM.displayName().contains("自定义"));
    }

    @Test
    void settersAcceptKeysAndNullAndFallBackToAuto() {
        DownloadSource.setMojangMode("official");
        assertEquals(Mode.OFFICIAL, DownloadSource.mojangMode());
        DownloadSource.setMojangMode((String) null);
        assertEquals(Mode.AUTO, DownloadSource.mojangMode());
        DownloadSource.setMojangMode((Mode) null);
        assertEquals(Mode.AUTO, DownloadSource.mojangMode());

        DownloadSource.setModMode("custom");
        assertEquals(Mode.CUSTOM, DownloadSource.modMode());
        DownloadSource.setModMode((String) null);
        assertEquals(Mode.AUTO, DownloadSource.modMode());
        DownloadSource.setModMode((Mode) null);
        assertEquals(Mode.AUTO, DownloadSource.modMode());
    }

    // ===== 原版 URL 重写 =====

    @Test
    void mojangAutoRewritesEveryKnownHostWithMirrorPathRules() {
        assertEquals(MIRROR + "/v1/packages/abc/manifest.json",
                DownloadSource.rewriteForMojang("https://piston-meta.mojang.com/v1/packages/abc/manifest.json"));
        assertEquals(MIRROR + "/v1/objects/abc/client.jar",
                DownloadSource.rewriteForMojang("https://piston-data.mojang.com/v1/objects/abc/client.jar"));
        assertEquals(MIRROR + "/mc/game/version_manifest_v2.json",
                DownloadSource.rewriteForMojang("https://launchermeta.mojang.com/mc/game/version_manifest_v2.json"));
        assertEquals(MIRROR + "/v1/objects/abc/client.jar",
                DownloadSource.rewriteForMojang("https://launcher.mojang.com/v1/objects/abc/client.jar"));
        assertEquals(MIRROR + "/maven/com/example/lib/1.0/lib-1.0.jar",
                DownloadSource.rewriteForMojang("https://libraries.minecraft.net/com/example/lib/1.0/lib-1.0.jar"));
        assertEquals(MIRROR + "/assets/ab/abcdef0123456789",
                DownloadSource.rewriteForMojang("https://resources.download.minecraft.net/ab/abcdef0123456789"));
    }

    @Test
    void mojangRewriteIsCaseInsensitiveOnHostAndKeepsQuery() {
        assertEquals(MIRROR + "/maven/com/example/lib-1.0.jar",
                DownloadSource.rewriteForMojang("https://LIBRARIES.MINECRAFT.NET/com/example/lib-1.0.jar"));
        assertEquals(MIRROR + "/v1/objects/abc/client.jar?x=1&y=2",
                DownloadSource.rewriteForMojang("https://piston-data.mojang.com/v1/objects/abc/client.jar?x=1&y=2"));
    }

    @Test
    void mojangAutoCandidatesAreMirrorThenOfficial() {
        String official = "https://piston-data.mojang.com/v1/objects/abc/client.jar";
        String mirrored = MIRROR + "/v1/objects/abc/client.jar";

        assertEquals(mirrored, DownloadSource.rewriteForMojang(official));
        assertEquals(official, DownloadSource.fallbackForMojang(official));
        assertEquals(List.of(mirrored, official), DownloadSource.mojangCandidates(official));
    }

    @Test
    void unknownHostsAndBlankUrlsAreLeftAlone() {
        String fabric = "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.15.0/fabric-loader-0.15.0.jar";
        assertEquals(fabric, DownloadSource.rewriteForMojang(fabric), "不在规则里的域名不应被改写");
        assertNull(DownloadSource.fallbackForMojang(fabric), "没有发生替换就没有回退地址");
        assertEquals(List.of(fabric), DownloadSource.mojangCandidates(fabric));

        assertNull(DownloadSource.rewriteForMojang(null));
        assertNull(DownloadSource.fallbackForMojang(null));
        assertEquals("   ", DownloadSource.rewriteForMojang("   "));
        assertNull(DownloadSource.fallbackForMojang("   "));
        assertTrue(DownloadSource.mojangCandidates(null).isEmpty());
        assertTrue(DownloadSource.mojangCandidates("   ").isEmpty());
    }

    @Test
    void mojangOfficialModeNeverTouchesUrls() {
        DownloadSource.setMojangMode(Mode.OFFICIAL);
        String official = "https://libraries.minecraft.net/com/example/lib/1.0/lib-1.0.jar";

        assertEquals(official, DownloadSource.rewriteForMojang(official));
        assertNull(DownloadSource.fallbackForMojang(official));
        assertEquals(List.of(official), DownloadSource.mojangCandidates(official));
        // 官方模式下即使填了自定义 base 也不生效
        DownloadSource.setMojangCustomBase("https://custom.example");
        assertEquals(official, DownloadSource.rewriteForMojang(official));
    }

    @Test
    void mojangCustomBaseIsNormalizedAndUsedForKnownHosts() {
        DownloadSource.setMojangMode(Mode.CUSTOM);
        DownloadSource.setMojangCustomBase("  mirror.example.test/base///  ");
        assertEquals("https://mirror.example.test/base", DownloadSource.mojangCustomBase(),
                "应去空白、去结尾斜杠并自动补 https://");
        assertEquals("https://mirror.example.test/base", DownloadSource.mojangMirrorRoot());

        String official = "https://libraries.minecraft.net/com/example/lib/1.0/lib-1.0.jar";
        String expected = "https://mirror.example.test/base/maven/com/example/lib/1.0/lib-1.0.jar";
        assertEquals(expected, DownloadSource.rewriteForMojang(official));
        assertEquals(List.of(expected, official), DownloadSource.mojangCandidates(official));

        DownloadSource.setMojangCustomBase("  http://lan.mirror:8080/  ");
        assertEquals("http://lan.mirror:8080", DownloadSource.mojangCustomBase(), "已有协议时不应重复添加");
        assertEquals("http://lan.mirror:8080/v1/objects/abc/client.jar",
                DownloadSource.rewriteForMojang("https://piston-data.mojang.com/v1/objects/abc/client.jar"));
    }

    @Test
    void mojangCustomModeWithBlankBaseFallsBackToDefaultMirror() {
        DownloadSource.setMojangMode(Mode.CUSTOM);
        DownloadSource.setMojangCustomBase("   ");
        assertEquals("", DownloadSource.mojangCustomBase());
        assertEquals(MIRROR, DownloadSource.mojangMirrorRoot());
        assertEquals(MIRROR + "/v1/objects/abc/client.jar",
                DownloadSource.rewriteForMojang("https://piston-data.mojang.com/v1/objects/abc/client.jar"));

        // AUTO 模式忽略自定义 base
        DownloadSource.setMojangMode(Mode.AUTO);
        DownloadSource.setMojangCustomBase("https://custom.example");
        assertEquals(MIRROR, DownloadSource.mojangMirrorRoot());
    }

    // ===== Mod CDN URL 重写 =====

    @Test
    void modAutoRewritesKnownCdnHosts() {
        assertEquals(MOD_MIRROR + "/data/AANobbMI/versions/abc/sodium.jar",
                DownloadSource.rewriteForMod("https://cdn.modrinth.com/data/AANobbMI/versions/abc/sodium.jar"));
        assertEquals(MOD_MIRROR + "/files/1234/567/jei.jar",
                DownloadSource.rewriteForMod("https://edge.forgecdn.net/files/1234/567/jei.jar"));
        assertEquals(MOD_MIRROR + "/files/2222/3333/mod.jar",
                DownloadSource.rewriteForMod("https://mediafilez.forgecdn.net/files/2222/3333/mod.jar"));
        assertEquals(MOD_MIRROR + "/files/4444/5555/mod.jar",
                DownloadSource.rewriteForMod("https://media.forgecdn.net/files/4444/5555/mod.jar"));
        assertEquals(MOD_MIRROR + "/data/x/y.jar?token=1",
                DownloadSource.rewriteForMod("https://cdn.modrinth.com/data/x/y.jar?token=1"));
    }

    @Test
    void modAutoCandidatesAreMirrorThenOfficial() {
        String official = "https://cdn.modrinth.com/data/AANobbMI/versions/abc/sodium.jar";
        String mirrored = MOD_MIRROR + "/data/AANobbMI/versions/abc/sodium.jar";

        assertEquals(mirrored, DownloadSource.rewriteForMod(official));
        assertEquals(official, DownloadSource.fallbackForMod(official));
        assertEquals(List.of(mirrored, official), DownloadSource.modCandidates(official));
        assertEquals(mirrored, DownloadSource.modMirrorUrl(official), "旧入口应返回镜像地址");
        assertEquals(MOD_MIRROR, DownloadSource.modMirrorRoot());
    }

    @Test
    void modUnknownHostsAndBlankUrlsAreLeftAlone() {
        String github = "https://raw.githubusercontent.com/example/mod/1.0/mod.jar";
        assertEquals(github, DownloadSource.rewriteForMod(github));
        assertNull(DownloadSource.fallbackForMod(github));
        assertEquals(List.of(github), DownloadSource.modCandidates(github));
        assertNull(DownloadSource.modMirrorUrl(github), "不认识的主机没有镜像可用");
        assertNull(DownloadSource.modMirrorUrl(null));
        assertNull(DownloadSource.modMirrorUrl("  "));

        assertNull(DownloadSource.rewriteForMod(null));
        assertNull(DownloadSource.fallbackForMod(null));
        assertEquals("   ", DownloadSource.rewriteForMod("   "));
        assertTrue(DownloadSource.modCandidates(null).isEmpty());
        assertTrue(DownloadSource.modCandidates("   ").isEmpty());
    }

    @Test
    void modOfficialAndCustomModes() {
        String cdn = "https://cdn.modrinth.com/data/x/y.jar";
        DownloadSource.setModMode(Mode.OFFICIAL);
        assertEquals(cdn, DownloadSource.rewriteForMod(cdn));
        assertNull(DownloadSource.fallbackForMod(cdn));
        assertEquals(List.of(cdn), DownloadSource.modCandidates(cdn));
        assertNull(DownloadSource.modMirrorUrl(cdn));

        DownloadSource.setModMode(Mode.CUSTOM);
        DownloadSource.setModCustomBase("mod-mirror.example/");
        assertEquals("https://mod-mirror.example", DownloadSource.modCustomBase());
        assertEquals("https://mod-mirror.example/data/x/y.jar", DownloadSource.rewriteForMod(cdn));
        assertEquals(List.of("https://mod-mirror.example/data/x/y.jar", cdn), DownloadSource.modCandidates(cdn));

        // 自定义 base 留空时退回默认 Mod 镜像
        DownloadSource.setModCustomBase("  ");
        assertEquals(MOD_MIRROR, DownloadSource.modMirrorRoot());
        assertEquals(MOD_MIRROR + "/data/x/y.jar", DownloadSource.rewriteForMod(cdn));
    }

    @Test
    void mojangAndModSettingsDoNotAffectEachOther() {
        String mojangOfficial = "https://piston-data.mojang.com/v1/objects/abc/client.jar";
        String modOfficial = "https://cdn.modrinth.com/data/x/y.jar";

        DownloadSource.setMojangMode(Mode.OFFICIAL);
        DownloadSource.setModMode(Mode.CUSTOM);
        DownloadSource.setModCustomBase("https://mod-mirror.example");
        assertEquals(mojangOfficial, DownloadSource.rewriteForMojang(mojangOfficial));
        assertEquals("https://mod-mirror.example/data/x/y.jar", DownloadSource.rewriteForMod(modOfficial));

        DownloadSource.setModMode(Mode.OFFICIAL);
        DownloadSource.setMojangMode(Mode.CUSTOM);
        DownloadSource.setMojangCustomBase("https://mc-mirror.example");
        assertEquals("https://mc-mirror.example/v1/objects/abc/client.jar",
                DownloadSource.rewriteForMojang(mojangOfficial));
        assertEquals(modOfficial, DownloadSource.rewriteForMod(modOfficial));
    }

    // ===== 学习式源排序 =====
    // 注意：SOURCE_STATS 是进程内静态状态且冷却依赖真实时钟，所以每个用例使用互不重复的 host。

    @Test
    void orderCandidatesWithoutSamplesKeepsPreferredFirst() {
        String a = "https://unmeasured-a-r1.example.test/x.jar";
        String b = "https://unmeasured-b-r1.example.test/x.jar";
        assertEquals(List.of(a, b), DownloadSource.orderCandidates(a, b));
        assertEquals(List.of(b, a), DownloadSource.orderCandidates(b, a));
        assertEquals(List.of(a), DownloadSource.orderCandidates(a, a), "重复地址只保留一个");
        assertEquals(List.of(b), DownloadSource.orderCandidates(null, b));
        assertEquals(List.of(a), DownloadSource.orderCandidates(a, null));
        assertTrue(DownloadSource.orderCandidates(null, null).isEmpty());
        assertTrue(DownloadSource.orderCandidates("  ", "").isEmpty());
        assertEquals(List.of(a), DownloadSource.orderCandidates(a, "   "));
    }

    @Test
    void fasterSampledSourceIsPromoted() {
        String slow = "https://slow-r2.example.test/a.jar";
        String fast = "https://fast-r2.example.test/a.jar";
        DownloadSource.recordSourceSuccess(slow, 900);
        DownloadSource.recordSourceSuccess(fast, 80);
        assertEquals(List.of(fast, slow), DownloadSource.orderCandidates(slow, fast),
                "回退源明显更快时应被提到前面");

        String fastPreferred = "https://fastpref-r2.example.test/a.jar";
        String slowFallback = "https://slowfb-r2.example.test/a.jar";
        DownloadSource.recordSourceSuccess(fastPreferred, 50);
        DownloadSource.recordSourceSuccess(slowFallback, 700);
        assertEquals(List.of(fastPreferred, slowFallback),
                DownloadSource.orderCandidates(fastPreferred, slowFallback), "首选本身更快时保持原顺序");
    }

    @Test
    void equalScoresKeepOriginalOrder() {
        String preferred = "https://tie-pref-r3.example.test/a.jar";
        String fallback = "https://tie-fb-r3.example.test/a.jar";
        DownloadSource.recordSourceSuccess(preferred, 120);
        DownloadSource.recordSourceSuccess(fallback, 120);
        assertEquals(List.of(preferred, fallback), DownloadSource.orderCandidates(preferred, fallback));
    }

    @Test
    void ewmaSmoothsLatencyTowardsRecentSamples() {
        String preferred = "https://ewma-pref-r4.example.test/a.jar";
        String fallback = "https://ewma-fb-r4.example.test/a.jar";
        DownloadSource.recordSourceSuccess(preferred, 1000);
        DownloadSource.recordSourceSuccess(preferred, 0);
        // EWMA = 0.7*1000 + 0.3*0 = 700ms < 750ms；若只看首次采样 1000ms 则回退源会排前面
        DownloadSource.recordSourceSuccess(fallback, 750);
        assertEquals(List.of(preferred, fallback), DownloadSource.orderCandidates(preferred, fallback));
    }

    @Test
    void failedSourceIsDemotedDuringCooldownAndRecoversOnSuccess() {
        String preferred = "https://cool-pref-r5.example.test/a.jar";
        String fallback = "https://cool-fb-r5.example.test/a.jar";
        DownloadSource.recordSourceSuccess(preferred, 500);
        DownloadSource.recordSourceSuccess(fallback, 10);
        assertEquals(List.of(fallback, preferred), DownloadSource.orderCandidates(preferred, fallback));

        DownloadSource.recordSourceFailure(fallback);
        assertEquals(List.of(preferred, fallback), DownloadSource.orderCandidates(preferred, fallback),
                "失败过的源在冷却期内即使之前很快也应排最后");

        DownloadSource.recordSourceSuccess(fallback, 5);
        assertEquals(List.of(fallback, preferred), DownloadSource.orderCandidates(preferred, fallback),
                "再次成功后应解除冷却");
    }

    @Test
    void unsampledFallbackDoesNotOutrankASampledHealthyPreferred() {
        String preferred = "https://mixed-pref-r8.example.test/a.jar";
        String fallback = "https://mixed-fb-r8.example.test/a.jar";
        DownloadSource.recordSourceSuccess(preferred, 120);
        // 回退源从未采样：不能因为「无样本记为 -1」就被排到实测健康的镜像前面
        assertEquals(List.of(preferred, fallback), DownloadSource.orderCandidates(preferred, fallback));

        // 但首选失败进入冷却后，冷却优先级最低，未采样的回退源应先顶上
        String failingPreferred = "https://mixed-failpref-r8.example.test/a.jar";
        String freshFallback = "https://mixed-freshfb-r8.example.test/a.jar";
        DownloadSource.recordSourceSuccess(failingPreferred, 30);
        DownloadSource.recordSourceFailure(failingPreferred);
        assertEquals(List.of(freshFallback, failingPreferred),
                DownloadSource.orderCandidates(failingPreferred, freshFallback));
    }

    @Test
    void preferredFailureDemotesItBehindTheFallback() {
        String preferred = "https://cool-pref-r6.example.test/a.jar";
        String fallback = "https://cool-fb-r6.example.test/a.jar";
        assertEquals(List.of(preferred, fallback), DownloadSource.orderCandidates(preferred, fallback));
        DownloadSource.recordSourceFailure(preferred);
        assertEquals(List.of(fallback, preferred), DownloadSource.orderCandidates(preferred, fallback));
    }

    @Test
    void statsAreKeyedByHostIgnoringCaseAndPath() {
        String preferred = "https://CaseHost-r7.example.test";
        String fallback = "https://casefb-r7.example.test";
        DownloadSource.recordSourceSuccess(preferred + "/one.jar", 500);
        DownloadSource.recordSourceSuccess(fallback + "/one.jar", 100);
        // 同 host 不同 path、不同大小写 → 命中同一份统计；500ms 的源应排在 100ms 的源之后
        assertEquals(List.of(fallback + "/two.jar", "https://CASEHOST-R7.EXAMPLE.TEST/two.jar"),
                DownloadSource.orderCandidates("https://CASEHOST-R7.EXAMPLE.TEST/two.jar", fallback + "/two.jar"));

        // 冷却按 host 生效：同 host 另一个 path 失败后，整源排最后
        DownloadSource.recordSourceFailure(fallback + "/three.jar");
        assertEquals(List.of("https://CASEHOST-R7.EXAMPLE.TEST/two.jar", fallback + "/two.jar"),
                DownloadSource.orderCandidates("https://CASEHOST-R7.EXAMPLE.TEST/two.jar", fallback + "/two.jar"));
    }

    @Test
    void nullUrlsAreIgnoredByLearningRecorders() {
        DownloadSource.recordSourceSuccess(null, 10);
        DownloadSource.recordSourceFailure(null);
        assertTrue(DownloadSource.orderCandidates(null, null).isEmpty());
    }
}
