package com.quest_markdown.doc;

import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.config.QuestMarkdownConfig;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

// 服务端 Markdown 文档读取与目录扫描仓库
public final class MarkdownDocumentRepository {
    private static final Pattern LANG_CODE_PATTERN = Pattern.compile("^[a-z]{2,3}_[a-z0-9]{2,4}$");
    // 与网络层 SyncDocPayload 的 writeUtf/readUtf 字符上限保持一致，避免超大文档编码断线
    public static final int MAX_SYNC_DOCUMENT_CHARS = 1_048_576;
    // 文档目录列表单次同步上限，防止超大目录或畸形网络包导致内存异常分配
    public static final int MAX_LISTED_DOCUMENTS = 4096;

    private static final String SAMPLE_EN = """
            # Welcome to Quest Markdown
            
            This description is loaded from an **external `.md` file** configured in `config/quest_markdown-common.toml`.
            
            > Tip: Edit this file in VS Code or Typora, then reopen the quest page to see changes immediately!
            
            ## LaTeX Math Formulas
            
            Inline math like $E = mc^2$ and $x = \\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}$, plus display integrals and matrices:
            
            $$
            \\int_{-\\infty}^{\\infty} e^{-x^2}\\,dx = \\sqrt{\\pi}
            $$
            
            $$
            A = \\begin{pmatrix} a & b \\\\ c & d \\end{pmatrix}, \\quad \\det(A) = ad - bc
            $$
            
            ## Mermaid Flowchart
            
            ```mermaid
            flowchart LR
                Start([Start]) --> Check{Materials Ready?}
                Check -->|Yes| Craft[Craft Core]
                Check -->|No| Gather[Gather Ores]
                Gather -.-> Check
                subgraph Upgrade Stage
                    Craft ==> Upgrade[Infuse Energy]
                    Upgrade --> Done((Complete))
                end
            ```
            
            ---
            
            ## Features & Table
            
            - **Bold**, *Italic*, ***Bold Italic***, ~~Strikethrough~~, and `Inline Code`
            - Native color codes like &6Gold &aGreen &bAqua
            - Clickable links: [CurseForge](https://www.curseforge.com/)
            
            ![Diamond](item:minecraft:diamond)
            
            | Feature | Status | Notes |
            | :--- | :---: | ---: |
            | External `.md` | Ready | Auto-synced in multiplayer |
            | LaTeX & Matrices | Ready | Offline JLaTeXMath rendering |
            | Mermaid Flowchart | Ready | Supports `flowchart` / `graph` & subgraphs |
            
            ```
            {quest_markdown:example.md}
            ```
            """;

    private static final String SAMPLE_ZH = """
            # 欢迎使用 Quest Markdown
            
            这段任务说明来自外部 **`.md` 文档**，文档根目录可在 `config/quest_markdown-common.toml` 中自由配置。
            
            > 提示：在 VS Code 或 Typora 中修改文档后，重新打开任务页面即可立即看到最新内容！
            
            ## LaTeX 数学公式
            
            支持行内公式，例如质能方程 $E = mc^2$ 与二次方程求根公式 $x = \\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}$，以及块级积分与矩阵：
            
            $$
            \\int_{-\\infty}^{\\infty} e^{-x^2}\\,dx = \\sqrt{\\pi}
            $$
            
            $$
            A = \\begin{pmatrix} a & b \\\\ c & d \\end{pmatrix}, \\quad \\det(A) = ad - bc
            $$
            
            ## Mermaid 流程图
            
            ```mermaid
            flowchart LR
                Start([开始制作]) --> Check{材料是否齐全?}
                Check -->|是| Craft[合成核心部件]
                Check -->|否| Gather[采集矿石]
                Gather -.-> Check
                subgraph 进阶阶段
                    Craft ==> Upgrade[充能升级]
                    Upgrade --> Done((任务完成))
                end
            ```
            
            ---
            
            ## 基础语法与表格
            
            - **粗体**、*斜体*、***粗斜体***、~~删除线~~ 与 `行内代码`
            - 兼容原版与 FTB 颜色码：&6金色 &a绿色 &b浅蓝
            - 可点击链接：[访问 CurseForge](https://www.curseforge.com/)
            
            ![钻石](item:minecraft:diamond)
            
            | 功能 | 状态 | 说明 |
            | :--- | :---: | ---: |
            | 外部 `.md` 引用 | 已支持 | 联机由服务端自动同步 |
            | LaTeX 公式 & 矩阵 | 已支持 | 离线本地 JLaTeXMath 渲染 |
            | Mermaid 流程图 | 已支持 | 支持 `flowchart` / `graph` 与子图 |
            
            ```
            {quest_markdown:example.md}
            ```
            """;

    private MarkdownDocumentRepository() {
    }

    public record LoadResult(
            boolean found,
            boolean unchanged,
            long lastModified,
            String content,
            String errorMessage
    ) {
        public static LoadResult missing() {
            return new LoadResult(false, false, 0L, "", "");
        }

        public static LoadResult error(String message) {
            return new LoadResult(false, false, 0L, "", message == null ? "Unknown error" : message);
        }

        public static LoadResult unchanged(long lastModified) {
            return new LoadResult(true, true, lastModified, "", "");
        }

        public static LoadResult ok(long lastModified, String content) {
            return new LoadResult(true, false, lastModified, content, "");
        }
    }

    public static Path resolveRootDirectory() {
        String configured = QuestMarkdownConfig.DOCS_DIRECTORY.get();
        if (configured == null || configured.isBlank()) {
            configured = "config/quest_markdown/docs";
        }
        Path raw = Path.of(configured.trim());
        Path resolved = raw.isAbsolute() ? raw : FMLPaths.GAMEDIR.get().resolve(raw);
        return resolved.toAbsolutePath().normalize();
    }

    public static void ensureDocsDirectory() {
        if (!QuestMarkdownConfig.AUTO_CREATE_DOCS_DIRECTORY.get()) {
            return;
        }
        Path root = resolveRootDirectory();
        if (Files.exists(root)) {
            return;
        }
        try {
            Files.createDirectories(root);
            Files.writeString(root.resolve("example.md"), SAMPLE_EN, StandardCharsets.UTF_8);
            Path zhDir = root.resolve("zh_cn");
            Files.createDirectories(zhDir);
            Files.writeString(zhDir.resolve("example.md"), SAMPLE_ZH, StandardCharsets.UTF_8);
            QuestMarkdown.LOGGER.info("Created default Quest Markdown docs directory at {}", root);
        } catch (IOException exception) {
            QuestMarkdown.LOGGER.error("Failed to create Quest Markdown docs directory {}", root, exception);
        }
    }

    private static final Set<String> ALLOWED_ASSET_EXTENSIONS = Set.of(".png", ".jpg", ".jpeg", ".gif", ".bmp");

    public record AssetLoadResult(
            boolean found,
            boolean unchanged,
            long lastModified,
            byte[] bytes,
            String errorMessage
    ) {
        public static AssetLoadResult missing() {
            return new AssetLoadResult(false, false, 0L, new byte[0], "");
        }

        public static AssetLoadResult error(String message) {
            return new AssetLoadResult(false, false, 0L, new byte[0], message == null ? "Unknown error" : message);
        }

        public static AssetLoadResult unchanged(long lastModified) {
            return new AssetLoadResult(true, true, lastModified, new byte[0], "");
        }

        public static AssetLoadResult ok(long lastModified, byte[] bytes) {
            return new AssetLoadResult(true, false, lastModified, bytes, "");
        }
    }

    // 读取文档目录下的本地静态图片或 GIF（包含 .drawio.png）
    // 支持相对于当前文档目录的 ../ 路径（兼顾 IDEA / VS Code / Typora 预览），同时严格限制归一化与真实路径均不得越出 docs 根目录
    public static AssetLoadResult loadAsset(
            String rawAssetPath,
            String docContextPath,
            String clientLanguage,
            long knownLastModified
    ) {
        if (rawAssetPath == null || rawAssetPath.isBlank()) {
            return AssetLoadResult.error("Empty asset path");
        }
        String cleaned = rawAssetPath.trim().replace('\\', '/');
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isEmpty() || cleaned.contains(":") || cleaned.contains("\0")) {
            return AssetLoadResult.error("Invalid asset path: " + rawAssetPath);
        }
        String lower = cleaned.toLowerCase(Locale.ROOT);
        boolean allowedExt = false;
        for (String ext : ALLOWED_ASSET_EXTENSIONS) {
            if (lower.endsWith(ext)) {
                allowedExt = true;
                break;
            }
        }
        if (!allowedExt) {
            return AssetLoadResult.error("Unsupported image extension: " + rawAssetPath);
        }

        Path root = resolveRootDirectory();
        if (!Files.isDirectory(root)) {
            return AssetLoadResult.missing();
        }
        Path realRoot = resolveRealRoot(root);

        List<Path> candidates = new ArrayList<>(4);
        // 1. 优先相对于当前已命中的 .md 文件所在目录解析（支持 ../ 跨语言子目录回指共享图片）
        if (docContextPath != null && !docContextPath.isBlank()) {
            Optional<String> sanitizedDoc = MarkdownDocumentReference.sanitizeRelativePath(docContextPath);
            if (sanitizedDoc.isPresent()) {
                Path matchedDoc = findMatchedDocument(root, realRoot, sanitizedDoc.get(), clientLanguage);
                if (matchedDoc != null && matchedDoc.getParent() != null) {
                    candidates.add(matchedDoc.getParent().resolve(cleaned));
                }
            }
        }
        // 2. 尝试客户端语言子目录、en_us 回退目录与 docs 根目录（与文档查找规则保持一致）
        if (QuestMarkdownConfig.ENABLE_LANGUAGE_FALLBACK.get()) {
            String lang = sanitizeLanguageCode(clientLanguage);
            if (!lang.isEmpty()) {
                candidates.add(root.resolve(lang).resolve(cleaned));
            }
            if (!"en_us".equals(lang)) {
                candidates.add(root.resolve("en_us").resolve(cleaned));
            }
        }
        candidates.add(root.resolve(cleaned));

        Path matched = null;
        boolean escapedRoot = false;
        for (Path rawCandidate : candidates) {
            Path normalized = rawCandidate.toAbsolutePath().normalize();
            if (!normalized.startsWith(root)) {
                escapedRoot = true;
                continue;
            }
            if (Files.isRegularFile(normalized)) {
                if (!isWithinRealRoot(normalized, root, realRoot)) {
                    escapedRoot = true;
                    continue;
                }
                matched = normalized;
                break;
            }
        }
        if (matched == null) {
            return escapedRoot
                    ? AssetLoadResult.error("Path escapes docs root: " + rawAssetPath)
                    : AssetLoadResult.missing();
        }

        try {
            long lastModified = Files.getLastModifiedTime(matched).toMillis();
            if (knownLastModified > 0L && knownLastModified == lastModified) {
                return AssetLoadResult.unchanged(lastModified);
            }
            long maxBytes = QuestMarkdownConfig.MAX_ASSET_BYTES.get();
            long size = Files.size(matched);
            if (size > maxBytes) {
                return AssetLoadResult.error("Asset exceeds maxAssetBytes (" + size + " > " + maxBytes + ")");
            }
            return AssetLoadResult.ok(lastModified, Files.readAllBytes(matched));
        } catch (IOException exception) {
            QuestMarkdown.LOGGER.error("Failed to read Markdown asset {}", matched, exception);
            return AssetLoadResult.error(exception.getMessage());
        }
    }

    private static Path resolveRealRoot(Path root) {
        try {
            return root.toRealPath();
        } catch (IOException ignored) {
            return root;
        }
    }

    // 校验归一化路径及符号链接解析后的真实路径均严格位于 docs 根目录内
    private static boolean isWithinRealRoot(Path normalized, Path root, Path realRoot) {
        if (!normalized.startsWith(root)) {
            return false;
        }
        try {
            return normalized.toRealPath().startsWith(realRoot);
        } catch (IOException ignored) {
            return false;
        }
    }

    private static Path findMatchedDocument(Path root, Path realRoot, String relativeDocPath, String clientLanguage) {
        List<Path> candidates = buildCandidates(root, relativeDocPath, clientLanguage);
        for (Path candidate : candidates) {
            Path normalized = candidate.toAbsolutePath().normalize();
            if (Files.isRegularFile(normalized) && isWithinRealRoot(normalized, root, realRoot)) {
                return normalized;
            }
        }
        return null;
    }

    public static LoadResult loadDocument(String rawDocPath, String clientLanguage, long knownLastModified) {
        Optional<String> sanitized = MarkdownDocumentReference.sanitizeRelativePath(rawDocPath);
        if (sanitized.isEmpty()) {
            return LoadResult.error("Invalid document path: " + rawDocPath);
        }

        Path root = resolveRootDirectory();
        if (!Files.isDirectory(root)) {
            ensureDocsDirectory();
        }
        if (!Files.isDirectory(root)) {
            return LoadResult.missing();
        }
        Path realRoot = resolveRealRoot(root);

        String relativePath = sanitized.get();
        List<Path> candidates = buildCandidates(root, relativePath, clientLanguage);
        Path matched = null;
        boolean escapedRoot = false;
        for (Path candidate : candidates) {
            Path normalized = candidate.toAbsolutePath().normalize();
            if (!normalized.startsWith(root)) {
                escapedRoot = true;
                continue;
            }
            if (Files.isRegularFile(normalized)) {
                if (!isWithinRealRoot(normalized, root, realRoot)) {
                    escapedRoot = true;
                    continue;
                }
                matched = normalized;
                break;
            }
        }
        if (matched == null) {
            return escapedRoot
                    ? LoadResult.error("Document path escapes docs root: " + rawDocPath)
                    : LoadResult.missing();
        }

        try {
            long lastModified = Files.getLastModifiedTime(matched).toMillis();
            if (knownLastModified > 0L && knownLastModified == lastModified) {
                return LoadResult.unchanged(lastModified);
            }

            long maxBytes = QuestMarkdownConfig.MAX_DOCUMENT_BYTES.get();
            long size = Files.size(matched);
            if (size > maxBytes) {
                return LoadResult.error("Document exceeds maxDocumentBytes (" + size + " > " + maxBytes + ")");
            }

            String content = Files.readString(matched, StandardCharsets.UTF_8);
            if (content.length() > MAX_SYNC_DOCUMENT_CHARS) {
                return LoadResult.error("Document exceeds sync character limit (" + content.length() + " > " + MAX_SYNC_DOCUMENT_CHARS + ")");
            }
            return LoadResult.ok(lastModified, content);
        } catch (IOException exception) {
            QuestMarkdown.LOGGER.error("Failed to read Markdown document {}", matched, exception);
            return LoadResult.error(exception.getMessage());
        }
    }

    public static List<String> listDocuments() {
        Path root = resolveRootDirectory();
        if (!Files.isDirectory(root)) {
            ensureDocsDirectory();
        }
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        Path realRoot = resolveRealRoot(root);

        Set<String> result = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        boolean langFallback = QuestMarkdownConfig.ENABLE_LANGUAGE_FALLBACK.get();
        try (Stream<Path> walk = Files.walk(root, 6)) {
            walk.filter(Files::isRegularFile).forEach(file -> {
                if (result.size() >= MAX_LISTED_DOCUMENTS) {
                    return;
                }
                Path normalized = file.toAbsolutePath().normalize();
                if (!isWithinRealRoot(normalized, root, realRoot)) {
                    return;
                }
                Path relative = root.relativize(normalized);
                String unixPath = relative.toString().replace('\\', '/');
                String lower = unixPath.toLowerCase(Locale.ROOT);
                if (!lower.endsWith(".md") && !lower.endsWith(".markdown")) {
                    return;
                }
                if (langFallback) {
                    int slash = unixPath.indexOf('/');
                    if (slash > 0) {
                        String firstSegment = unixPath.substring(0, slash).toLowerCase(Locale.ROOT);
                        if (LANG_CODE_PATTERN.matcher(firstSegment).matches()) {
                            String stripped = unixPath.substring(slash + 1);
                            if (!stripped.isEmpty()) {
                                result.add(stripped);
                                return;
                            }
                        }
                    }
                }
                result.add(unixPath);
            });
        } catch (IOException exception) {
            QuestMarkdown.LOGGER.error("Failed to scan Quest Markdown docs directory {}", root, exception);
        }
        return new ArrayList<>(result);
    }

    private static List<Path> buildCandidates(Path root, String relativePath, String clientLanguage) {
        List<Path> candidates = new ArrayList<>(3);
        if (QuestMarkdownConfig.ENABLE_LANGUAGE_FALLBACK.get()) {
            String lang = sanitizeLanguageCode(clientLanguage);
            if (!lang.isEmpty()) {
                candidates.add(root.resolve(lang).resolve(relativePath));
            }
            if (!"en_us".equals(lang)) {
                candidates.add(root.resolve("en_us").resolve(relativePath));
            }
        }
        candidates.add(root.resolve(relativePath));
        return candidates;
    }

    private static String sanitizeLanguageCode(String language) {
        if (language == null) {
            return "";
        }
        String normalized = language.trim().toLowerCase(Locale.ROOT);
        return LANG_CODE_PATTERN.matcher(normalized).matches() ? normalized : "";
    }
}
