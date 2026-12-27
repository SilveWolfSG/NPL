package com.yjx.launcher.auth;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountStoreConcurrencyTest {

    @TempDir
    Path tempDir;

    private String previousHome;
    private Path home;

    @BeforeEach
    void setUp() throws IOException {
        previousHome = System.getProperty("user.home");
        home = tempDir.resolve("home");
        Files.createDirectories(home);
        System.setProperty("user.home", home.toString());
        AccountStore.resetCipherForTests();
    }

    @AfterEach
    void tearDown() {
        AccountStore.resetCipherForTests();
        if (previousHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", previousHome);
        }
    }

    private Path store() {
        return AuthTestSupport.newStorePath(home);
    }

    @Test
    void concurrentLoadSaveAndClearNeverExposeCorruptOrPartialState() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);

        AccountStore.StoredAccount accountA = AuthTestSupport.microsoftAccount();
        AccountStore.StoredAccount accountB = new AccountStore.StoredAccount("microsoft", "UnitTestPlayerTwo",
                "00000000-0000-0000-0000-000000000002", "fake-access-token-b", "fake-refresh-token-b",
                "222", AuthTestSupport.ACQUIRED_AT);

        int threads = 6;
        int iterations = 40;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                final int worker = t;
                futures.add(pool.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < iterations; i++) {
                            int op = (worker + i) % 5;
                            switch (op) {
                                case 0, 2 -> {
                                    AccountStore.LoadResult r = AccountStore.load();
                                    if (r.status() == AccountStore.LoadStatus.OK) {
                                        if (!accountA.equals(r.account()) && !accountB.equals(r.account())) {
                                            errors.add(new AssertionError("读到了未知账号：" + r.account()));
                                        }
                                        if (r.message() != null) {
                                            errors.add(new AssertionError("正常账号不应带告警：" + r.message()));
                                        }
                                    } else if (r.status() == AccountStore.LoadStatus.MISSING) {
                                        if (r.account() != null || r.message() != null) {
                                            errors.add(new AssertionError("MISSING 时账号和消息应为空"));
                                        }
                                    } else {
                                        errors.add(new AssertionError("并发读取出现异常状态：" + r.status() + " / " + r.message()));
                                    }
                                }
                                case 1 -> AccountStore.save(accountA);
                                case 3 -> AccountStore.save(accountB);
                                default -> AccountStore.clear();
                            }
                        }
                    } catch (Throwable e) {
                        errors.add(e);
                    }
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }

        if (!errors.isEmpty()) {
            Throwable first = errors.peek();
            throw new AssertionError("并发操作出现 " + errors.size() + " 个错误，首个：" + first, first);
        }

        AccountStore.LoadResult last = AccountStore.load();
        assertTrue(last.status() == AccountStore.LoadStatus.OK || last.status() == AccountStore.LoadStatus.MISSING,
                "并发结束后状态应为有效账号或 MISSING，实际=" + last.status());
        if (last.status() == AccountStore.LoadStatus.OK) {
            assertTrue(accountA.equals(last.account()) || accountB.equals(last.account()));
            assertNull(last.message());
        }

        if (Files.exists(store())) {
            String onDisk = AuthTestSupport.text(store());
            assertTrue(onDisk.contains("\"version\": 2"));
            assertTrue(onDisk.contains("\"protection\": \"dpapi\""));
            assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
            assertFalse(onDisk.contains(AuthTestSupport.REFRESH));
            assertFalse(onDisk.contains("fake-access-token-b"));
            assertFalse(onDisk.contains("fake-refresh-token-b"));
        }
        try (Stream<Path> files = Files.list(store().getParent())) {
            List<Path> leftovers = files
                    .filter(p -> !p.equals(store()) && !AuthTestSupport.isAccountMetadataFile(p))
                    .toList();
            assertEquals(List.of(), leftovers, "并发结束后不应残留临时文件");
        }

        // 串行收尾：保存后读取一致，删除后回到 MISSING
        AccountStore.save(accountA);
        AccountStore.LoadResult afterSave = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, afterSave.status());
        assertEquals(accountA, afterSave.account());
        AccountStore.clear();
        AccountStore.LoadResult afterClear = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.MISSING, afterClear.status());
        assertNull(afterClear.account());
    }
}
