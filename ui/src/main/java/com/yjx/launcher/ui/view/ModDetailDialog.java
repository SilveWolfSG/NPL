package com.yjx.launcher.ui.view;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.mod.ModScanner;
import com.yjx.launcher.mod.ResourceProject;
import com.yjx.launcher.mod.ResourceSearcher;
import com.yjx.launcher.ui.LaunchController;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 资源详情对话框（Mod 页用）：列出该资源在「筛选版本 + 加载器」下可用的文件，并逐个下载。
 *
 * <p>数据来自 {@code ResourceSearcher.versions(project, mcVersion, loaders)}；下载目标目录
 * 是「安装到」那个已安装版本的 {@code modsDir}（版本隔离下是 versions/&lt;id&gt;/mods）。
 * 同名文件已存在时按钮直接显示「已安装」。</p>
 *
 * <p><b>依赖</b>：版本文件声明的必需依赖会显示成「需要前置：<名字>」按钮，点击在<b>本对话框内</b>
 * 跳到该依赖的详情（不跳浏览器）；左上角「‹ 返回」回到之前看的资源。</p>
 */
public final class ModDetailDialog {

    private final Stage stage = new Stage();
    private final LaunchController controller;
    private final LaunchBar launchBar;
    private final String mcVersion;
    private final Set<LoaderType> loaders;
    private final LauncherService.InstalledVersion target;
    private final Runnable onDownloaded;

    private final Deque<ResourceProject> history = new ArrayDeque<>();
    private ResourceProject project;

    private final Label titleLabel = new Label();
    private final Label subtitleLabel = new Label();
    private final Label descriptionLabel = new Label();
    private final Button backButton = new Button("‹ 返回");
    private final VBox rowsBox = new VBox(8);
    private final Label statusLabel = new Label("正在获取可用文件…");
    private final List<Button> downloadButtons = new ArrayList<>();

    /** 依赖标题缓存（key = source:projectId），以及查询过的 key（避免重复请求）。 */
    private final Map<String, String> dependencyTitles = new HashMap<>();
    private final Set<String> dependencyFetching = new HashSet<>();
    /** 同一个依赖可能出现在多个文件行里，标题回来时要一起更新。 */
    private final Map<String, List<Button>> dependencyButtons = new HashMap<>();
    /** 依赖项目详情缓存（判断「已安装」要用 slug 比对 jar 里的 modId）。 */
    private final Map<String, ResourceProject> dependencyProjects = new HashMap<>();
    /** 目标版本已安装的 mod id（判断前置是否已装）。 */
    private Set<String> installedModIds = Set.of();
    /** 文件列表请求序号：返回 / 跳转前置后，旧项目的迟到回调作废。 */
    private long versionsSeq;

    private boolean closed;
    private double dragX;
    private double dragY;

    public ModDetailDialog(Window owner, LaunchController controller, LaunchBar launchBar,
                           ResourceProject project, String mcVersion, Set<LoaderType> loaders,
                           LauncherService.InstalledVersion target, Runnable onDownloaded) {
        this.controller = controller;
        this.launchBar = launchBar;
        this.project = project;
        this.mcVersion = mcVersion;
        this.loaders = loaders == null ? Set.of() : Set.copyOf(loaders);
        this.target = target;
        this.onDownloaded = onDownloaded;

        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.initStyle(StageStyle.UNDECORATED);
        stage.setResizable(false);

        Scene scene = new Scene(buildRoot(), 660, 470);
        var css = ModDetailDialog.class.getResource("/com/yjx/launcher/ui/launcher.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }
        // 这个对话框之前漏了主题装配：CSS 里的 -np-* 变量全缺，背景退成白色、不跟主题走。
        // 其他对话框（RenameDialog / SkinDialog / LoginDialog…）都有这一行。
        com.yjx.launcher.ui.config.UiTheme.decorate(scene.getRoot());
        stage.setScene(scene);
        stage.setOnHidden(e -> closed = true);

        // 没有系统标题栏：整块卡片可拖动（按钮区域不触发）
        scene.getRoot().setOnMousePressed(e -> {
            dragX = e.getScreenX() - stage.getX();
            dragY = e.getScreenY() - stage.getY();
        });
        scene.getRoot().setOnMouseDragged(e -> {
            if (!isOverControl(e.getTarget())) {
                stage.setX(e.getScreenX() - dragX);
                stage.setY(e.getScreenY() - dragY);
            }
        });
    }

    // ===== 对外 =====

    public void show() {
        stage.show();
        renderProjectHeader();
        loadVersions();
        // 前置已装检测：扫目标 mods 目录（452 个 jar 的整合包要读几百次 zip，放后台），
        // 扫完把「需要前置」按钮刷新成「✓ 已安装」
        if (target != null) {
            Thread thread = new Thread(() -> {
                Set<String> ids = ModScanner.enabledModIds(controller.modsDir(target.id()));
                javafx.application.Platform.runLater(() -> {
                    if (!closed) {
                        installedModIds = ids;
                        refreshDependencyStates();
                    }
                });
            }, "npl-scan-deps");
            thread.setDaemon(true);
            thread.start();
        }
    }

    public Stage stage() {
        return stage;
    }

    public int versionCount() {
        return downloadButtons.size();
    }

    public String statusText() {
        return statusLabel.getText();
    }

    /** 当前各行的按钮文字（预览脚本诊断用）。 */
    public List<String> downloadStates() {
        List<String> out = new ArrayList<>();
        for (Button button : downloadButtons) {
            out.add(button.getText() + (button.isDisable() ? "(禁用)" : ""));
        }
        return out;
    }

    /** 点第一个可下载的按钮（预览脚本用）。 */
    public void clickFirstDownload() {
        for (Button button : downloadButtons) {
            if ("下载".equals(button.getText()) || "重试".equals(button.getText())) {
                button.fire();
                return;
            }
        }
    }

    public boolean isFirstDownloaded() {
        return !downloadButtons.isEmpty() && "已安装".equals(downloadButtons.get(0).getText());
    }

    /** 当前展示的项目 id（预览脚本断言跳转用）。 */
    public String currentProjectId() {
        return project == null ? null : project.id();
    }

    /** 是否有「返回」可回（依赖跳转过至少一层）。 */
    public boolean canGoBack() {
        return !history.isEmpty();
    }

    public void close() {
        if (stage.isShowing()) {
            stage.close();
        }
        closed = true;
    }

    // ===== UI 骨架 =====

    private VBox buildRoot() {
        backButton.getStyleClass().add("ghost-button");
        backButton.setOnAction(e -> goBack());
        backButton.setVisible(false);
        backButton.setManaged(false);

        titleLabel.getStyleClass().add("mod-detail-title");
        HBox titleRow = new HBox(10, backButton, titleLabel);
        titleRow.setAlignment(Pos.CENTER_LEFT);

        subtitleLabel.getStyleClass().add("mod-meta");

        descriptionLabel.getStyleClass().add("mod-detail-desc");
        descriptionLabel.setWrapText(true);

        ScrollPane scroll = new ScrollPane(rowsBox);
        scroll.getStyleClass().add("mod-detail-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setPrefViewportHeight(260);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        statusLabel.getStyleClass().add("section-hint");
        statusLabel.setWrapText(true);

        Button closeButton = new Button("关闭");
        closeButton.getStyleClass().add("ghost-button");
        closeButton.setOnAction(e -> close());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox footer = new HBox(10, statusLabel, spacer, closeButton);
        footer.setAlignment(Pos.CENTER_LEFT);

        VBox root = new VBox(12, titleRow, subtitleLabel, descriptionLabel, scroll, footer);
        root.getStyleClass().add("mod-detail-root");
        root.setPadding(new Insets(20));
        return root;
    }

    // ===== 导航 =====

    /** 切换到某个项目；{@code pushHistory} 为 true 时把当前项目压栈（依赖跳转）。 */
    private void showProject(ResourceProject next, boolean pushHistory) {
        if (next == null || closed) {
            return;
        }
        if (pushHistory && project != null) {
            history.push(project);
        }
        project = next;
        renderProjectHeader();
        loadVersions();
    }

    private void goBack() {
        ResourceProject previous = history.poll();
        if (previous == null) {
            return;
        }
        project = previous;
        renderProjectHeader();
        loadVersions();
    }

    private void renderProjectHeader() {
        String title = project == null || project.title() == null || project.title().isBlank()
                ? "(未命名)" : project.title();
        titleLabel.setText(title);
        stage.setTitle("资源详情 - " + title);

        String targetText = target == null ? "未选择安装目标" : target.displayName();
        String author = project == null || project.author() == null ? "未知作者" : project.author();
        String downloads = project == null ? "0" : project.downloadsText();
        String source = project == null ? "" : project.sourceLabel();
        subtitleLabel.setText(author + " · " + downloads + " 下载 · " + source + " · 安装到 " + targetText);

        descriptionLabel.setText(project == null || project.description() == null ? "" : project.description());

        boolean canBack = !history.isEmpty();
        backButton.setVisible(canBack);
        backButton.setManaged(canBack);
    }

    private void loadVersions() {
        if (project == null || closed) {
            return;
        }
        long seq = ++versionsSeq;
        rowsBox.getChildren().clear();
        downloadButtons.clear();
        dependencyButtons.clear();
        statusLabel.setText("正在获取可用文件…");
        controller.loadResourceVersions(project, mcVersion, loaders,
                versions -> {
                    if (seq == versionsSeq) {
                        render(versions);
                    }
                },
                error -> {
                    if (seq == versionsSeq) {
                        failed(error);
                    }
                });
    }

    // ===== 数据 =====

    private void render(List<ResourceSearcher.ResourceVersion> versions) {
        if (closed || project == null) {
            return;
        }
        rowsBox.getChildren().clear();
        downloadButtons.clear();
        dependencyButtons.clear();
        if (versions == null || versions.isEmpty()) {
            statusLabel.setText("当前筛选条件下没有可用的文件（试试把版本/加载器放宽）");
            return;
        }

        // 没筛选版本时一个 mod 可能返回上百个文件，按 MC 大版本折叠（1.20 / 1.21 …）
        Map<String, List<ResourceSearcher.ResourceVersion>> groups = new LinkedHashMap<>();
        for (ResourceSearcher.ResourceVersion version : versions) {
            if (version.fileName() == null || version.fileName().isBlank()) {
                continue;
            }
            groups.computeIfAbsent(majorVersionOf(version), key -> new ArrayList<>()).add(version);
        }
        List<Map.Entry<String, List<ResourceSearcher.ResourceVersion>>> ordered =
                new ArrayList<>(groups.entrySet());
        ordered.sort((a, b) -> compareMajorVersions(b.getKey(), a.getKey()));

        boolean first = true;
        for (Map.Entry<String, List<ResourceSearcher.ResourceVersion>> entry : ordered) {
            rowsBox.getChildren().add(buildVersionGroup(entry.getKey(), entry.getValue(), first));
            first = false;
        }
        statusLabel.setText(ordered.size() <= 1
                ? "共 " + versions.size() + " 个可用文件"
                : "共 " + versions.size() + " 个可用文件 · " + ordered.size() + " 个大版本（点标题展开）");
    }

    /** 一个大版本分组：标题可点折叠，默认只展开最新那一组。 */
    private VBox buildVersionGroup(String majorVersion, List<ResourceSearcher.ResourceVersion> versions,
                                   boolean expanded) {
        Label arrow = new Label(expanded ? "▾" : "›");
        arrow.getStyleClass().add("group-arrow");
        Label title = new Label(majorVersion);
        title.getStyleClass().add("group-title");
        Label count = new Label(versions.size() + " 个文件");
        count.getStyleClass().add("group-count");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox header = new HBox(10, arrow, title, count, spacer);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("group-header");

        VBox content = new VBox(8);
        content.getStyleClass().add("group-content");
        int shown = 0;
        for (ResourceSearcher.ResourceVersion version : versions) {
            if (shown >= MAX_FILES_PER_GROUP) {
                Label more = new Label("…还有 " + (versions.size() - shown) + " 个文件未显示，可缩小版本筛选");
                more.getStyleClass().add("section-hint");
                content.getChildren().add(more);
                break;
            }
            content.getChildren().add(buildRow(version));
            shown++;
        }
        content.setVisible(expanded);
        content.setManaged(expanded);

        Runnable toggle = () -> {
            boolean open = !content.isVisible();
            content.setVisible(open);
            content.setManaged(open);
            arrow.setText(open ? "▾" : "›");
        };
        header.setOnMouseClicked(e -> toggle.run());

        VBox group = new VBox(8, header, content);
        group.getStyleClass().add("group");
        return group;
    }

    /** 大版本键：1.20.1 → 1.20；快照 / 没标注版本的归到「其他版本」。 */
    private static String majorVersionOf(ResourceSearcher.ResourceVersion version) {
        if (version.gameVersions() != null) {
            for (String value : version.gameVersions()) {
                if (value == null) {
                    continue;
                }
                var matcher = MAJOR_VERSION.matcher(value.strip());
                if (matcher.matches()) {
                    return matcher.group(1);
                }
            }
        }
        return "其他版本";
    }

    private static final java.util.regex.Pattern MAJOR_VERSION =
            java.util.regex.Pattern.compile("^(\\d+\\.\\d+)(\\.\\d+)?$");

    private static final int MAX_FILES_PER_GROUP = 30;

    /** 大版本倒序（新的在上），「其他版本」永远垫底。 */
    private static int compareMajorVersions(String a, String b) {
        boolean aOther = "其他版本".equals(a);
        boolean bOther = "其他版本".equals(b);
        if (aOther != bOther) {
            return aOther ? -1 : 1;
        }
        if (aOther) {
            return 0;
        }
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        int length = Math.min(pa.length, pb.length);
        for (int i = 0; i < length; i++) {
            int cmp = Integer.compare(parseIntSafe(pa[i]), parseIntSafe(pb[i]));
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(pa.length, pb.length);
    }

    private static int parseIntSafe(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void failed(String message) {
        if (closed) {
            return;
        }
        statusLabel.setText("获取可用文件失败：" + message);
    }

    private VBox buildRow(ResourceSearcher.ResourceVersion version) {
        String number = version.versionNumber() == null || version.versionNumber().isBlank()
                ? version.name() : version.versionNumber();
        Label versionLabel = new Label(number == null || number.isBlank() ? "未命名版本" : number);
        versionLabel.getStyleClass().add("mod-detail-version");

        String size = version.size() > 0 ? ResourceSearcher.sizeText(version.size()) : "大小未知";
        Label meta = new Label(version.fileName() + " · " + size + " · "
                + ("curseforge".equals(version.source()) ? "CurseForge" : "Modrinth"));
        meta.getStyleClass().add("mod-meta");
        meta.setWrapText(true);

        Label compat = new Label(compatText(version));
        compat.getStyleClass().add("mod-tag");

        VBox text = new VBox(3, versionLabel, meta, compat);
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);

        Path dir = target == null ? null : controller.modsDir(target.id());
        Button download = new Button("下载");
        download.getStyleClass().add("ghost-button");
        // 防止长文件名把按钮压成「...」
        download.setMinWidth(Region.USE_PREF_SIZE);
        downloadButtons.add(download);

        if (dir == null) {
            download.setText("无目标版本");
            download.setDisable(true);
            statusLabel.setText("没有选择安装目标，先在筛选条下方选一个已安装版本");
        } else if (Files.isRegularFile(dir.resolve(version.fileName()))) {
            download.setText("已安装");
            download.setDisable(true);
        } else {
            download.setOnAction(e -> startDownload(version, download));
        }

        HBox row = new HBox(12, text, download);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("mod-detail-row");

        VBox box = new VBox(3, row);
        List<ResourceSearcher.ResourceDependency> required = requiredDependenciesOf(version);
        if (!required.isEmpty()) {
            box.getChildren().add(buildDependencyRow(required));
        }
        if (!matchesTargetLoader(version)) {
            Label warn = new Label("⚠ 这是 " + loaderNames(version) + " 版本，与安装目标（"
                    + target.loaderType().displayName() + "）不一致，装了也加载不了");
            warn.getStyleClass().add("mod-warning");
            warn.setWrapText(true);
            box.getChildren().add(warn);
        }
        return box;
    }

    /**
     * 文件的加载器是否与「安装到」目标一致。
     * 目标没加载器（原版）或文件没标加载器（通用）时不提醒，避免误报。
     */
    private boolean matchesTargetLoader(ResourceSearcher.ResourceVersion version) {
        if (target == null || target.loaderType() == null
                || version.loaders() == null || version.loaders().isEmpty()) {
            return true;
        }
        String wanted = target.loaderType().displayName();
        for (String loader : version.loaders()) {
            if (loader != null && loader.strip().equalsIgnoreCase(wanted)) {
                return true;
            }
        }
        return false;
    }

    private static String loaderNames(ResourceSearcher.ResourceVersion version) {
        if (version.loaders() == null || version.loaders().isEmpty()) {
            return "未知加载器";
        }
        return String.join(" / ", version.loaders());
    }

    private static List<ResourceSearcher.ResourceDependency> requiredDependenciesOf(
            ResourceSearcher.ResourceVersion version) {
        if (version.dependencies() == null || version.dependencies().isEmpty()) {
            return List.of();
        }
        List<ResourceSearcher.ResourceDependency> out = new ArrayList<>();
        for (ResourceSearcher.ResourceDependency dep : version.dependencies()) {
            if (dep.required() && dep.projectId() != null && !dep.projectId().isBlank()) {
                out.add(dep);
            }
        }
        return out;
    }

    private HBox buildDependencyRow(List<ResourceSearcher.ResourceDependency> dependencies) {
        Label prefix = new Label("需要前置：");
        prefix.getStyleClass().add("mod-meta");
        HBox row = new HBox(6, prefix);
        row.setAlignment(Pos.CENTER_LEFT);
        for (ResourceSearcher.ResourceDependency dep : dependencies) {
            Button button = new Button(depLabel(dep));
            button.getStyleClass().add("ghost-button");
            button.setOnAction(e -> openDependency(dep));
            row.getChildren().add(button);
            registerDependencyButton(dep, button);
        }
        return row;
    }

    private void registerDependencyButton(ResourceSearcher.ResourceDependency dep, Button button) {
        String key = dependencyKey(dep);
        String known = dependencyTitles.get(key);
        if (known != null) {
            button.setText(known);
            return;
        }
        dependencyButtons.computeIfAbsent(key, k -> new ArrayList<>()).add(button);
        fetchDependencyTitle(dep);
    }

    private void fetchDependencyTitle(ResourceSearcher.ResourceDependency dep) {
        String key = dependencyKey(dep);
        if (dependencyFetching.contains(key)) {
            return;
        }
        dependencyFetching.add(key);
        controller.loadResourceProject(dep.source(), dep.projectId(),
                loaded -> {
                    if (closed) {
                        return;
                    }
                    String title = loaded == null || loaded.title() == null || loaded.title().isBlank()
                            ? dep.projectId() : loaded.title();
                    dependencyProjects.put(key, loaded);
                    dependencyTitles.put(key, title);
                    boolean installed = isDependencyInstalled(loaded, dep.projectId());
                    for (Button button : dependencyButtons.getOrDefault(key, List.of())) {
                        button.setText(installed ? "✓ " + title + "（已安装）" : title);
                    }
                },
                error -> {
                    // 查不到标题就保留 id 显示，点击依然能跳转
                    dependencyFetching.remove(key);
                });
    }

    /** mods 目录扫描完成后，按最新结果刷新所有「需要前置」按钮。 */
    private void refreshDependencyStates() {
        for (Map.Entry<String, List<Button>> entry : dependencyButtons.entrySet()) {
            String key = entry.getKey();
            String title = dependencyTitles.get(key);
            if (title == null) {
                continue;
            }
            boolean installed = isDependencyInstalled(dependencyProjects.get(key), null);
            for (Button button : entry.getValue()) {
                button.setText(installed ? "✓ " + title + "（已安装）" : title);
            }
        }
    }

    /**
     * 依赖是否已装在目标 mods 目录里：拿依赖项目的 slug（缺省用兜底 id）和 jar 里的 modId 比对。
     *
     * <p>Modrinth 的 projectId（如 AANobbMI）不是 mod id，必须先查项目拿 slug；
     * 个别 mod 两者不一致（fabric-api 的 jar modId 是 fabric），单独兜一下。</p>
     */
    private boolean isDependencyInstalled(ResourceProject loaded, String fallbackId) {
        if (installedModIds.isEmpty()) {
            return false;
        }
        Set<String> candidates = new java.util.LinkedHashSet<>();
        if (loaded != null && loaded.slug() != null && !loaded.slug().isBlank()) {
            candidates.add(loaded.slug().strip());
        }
        if (fallbackId != null && !fallbackId.isBlank()) {
            candidates.add(fallbackId.strip());
        }
        if (candidates.stream().anyMatch(s -> s.equalsIgnoreCase("fabric-api"))) {
            candidates.add("fabric");
        }
        for (String candidate : candidates) {
            for (String id : installedModIds) {
                if (id.equalsIgnoreCase(candidate)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void openDependency(ResourceSearcher.ResourceDependency dep) {
        statusLabel.setText("正在打开前置 " + depLabel(dep) + " …");
        controller.loadResourceProject(dep.source(), dep.projectId(),
                loaded -> showProject(loaded, true),
                error -> {
                    if (!closed) {
                        statusLabel.setText("打开前置失败：" + error);
                    }
                });
    }

    private static String dependencyKey(ResourceSearcher.ResourceDependency dep) {
        return (dep.source() == null ? "modrinth" : dep.source()) + ":" + dep.projectId();
    }

    private static String depLabel(ResourceSearcher.ResourceDependency dep) {
        return dep.projectId() == null || dep.projectId().isBlank() ? "未知前置" : dep.projectId();
    }

    private static String compatText(ResourceSearcher.ResourceVersion version) {
        List<String> parts = new ArrayList<>();
        if (version.gameVersions() != null && !version.gameVersions().isEmpty()) {
            List<String> versions = version.gameVersions();
            parts.add(versions.size() > 4
                    ? String.join(" / ", versions.subList(0, 4)) + " …"
                    : String.join(" / ", versions));
        }
        if (version.loaders() != null && !version.loaders().isEmpty()) {
            parts.add(String.join(" / ", version.loaders()));
        }
        return parts.isEmpty() ? "通用" : String.join(" · ", parts);
    }

    private void startDownload(ResourceSearcher.ResourceVersion version, Button button) {
        if (target == null) {
            statusLabel.setText("没有选择安装目标，无法下载");
            return;
        }
        Path dir = controller.modsDir(target.id());
        button.setText("下载中…");
        button.setDisable(true);
        boolean started = controller.downloadResource(version, dir, target.id(), launchBar,
                saved -> {
                    button.setText("已安装");
                    button.setDisable(true);
                    statusLabel.setText("已安装 " + version.fileName());
                    if (onDownloaded != null) {
                        onDownloaded.run();
                    }
                },
                error -> {
                    button.setText("重试");
                    button.setDisable(false);
                    statusLabel.setText("下载失败：" + error);
                });
        if (!started) {
            button.setText("下载");
            button.setDisable(false);
            statusLabel.setText("正在安装/启动，稍后再下载");
        }
    }

    private static boolean isOverControl(Object target) {
        if (!(target instanceof javafx.scene.Node node)) {
            return true;
        }
        while (node != null) {
            if (node instanceof javafx.scene.control.Control) {
                return true;
            }
            node = node.getParent();
        }
        return false;
    }
}
