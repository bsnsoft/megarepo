package de.bsnsoft.megarepo.format.pypi.simple;

import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rewrites the download links in a simple index page of an upstream, so that they lead through
 * MegaRepo.
 *
 * <p>Where an index keeps its files is up to it (PEP 503): pypi.org links to another host,
 * pypiserver to {@code /packages/…}, Artifactory and Nexus to {@code ../../packages/…}, devpi to
 * {@code ../../+f/…} and PyTorch to {@code /whl/…}. So every link counts, and it is resolved the
 * way a client would do it.
 */
@Component
public class PypiProxyUrlRewriter {

    private static final Pattern LINK = Pattern.compile(
            "(<a\\s(?:[^>]*?\\s)?href\\s*=\\s*)(?:\"([^\"]*)\"|'([^']*)')", Pattern.CASE_INSENSITIVE);

    // PEP 658 metadata attributes — pip uses these to request .whl.metadata files
    // which MegaRepo doesn't serve. Stripping them makes pip fall back to downloading the wheel.
    private static final Pattern PEP658_ATTR_PATTERN = Pattern.compile(
            "\\s+data-(?:dist-info-metadata|core-metadata)=\"[^\"]*\"",
            Pattern.CASE_INSENSITIVE
    );

    /** @param urlMappings where the upstream has each file, by the name it has in MegaRepo */
    public record RewriteResult(String rewrittenHtml, Map<String, String> urlMappings) {}

    /**
     * For example {@code https://files.pythonhosted.org/packages/ab/cd/requests-2.33.0.tar.gz#sha256=…}
     * becomes {@code ../../packages/requests-2.33.0.tar.gz#sha256=…}. The checksum stays, because
     * clients compare the file with it, and uv and Poetry write it into their lock files.
     *
     * @param page the address of the page at the upstream
     */
    public RewriteResult rewrite(String html, String page) {
        // The page is a directory, also if it has been asked for without the slash.
        URI base = URI.create(page.endsWith("/") ? page : page + "/");
        Map<String, String> mappings = new HashMap<>();
        StringBuilder rewritten = new StringBuilder();
        Matcher link = LINK.matcher(html);
        while (link.find()) {
            String href = HtmlUtils.htmlUnescape(link.group(2) != null ? link.group(2) : link.group(3)).trim();
            URI target = resolve(base, href);
            String file = target == null ? null : fileName(target);
            if (file == null) {
                continue;
            }
            mappings.put(UriUtils.decode(file, StandardCharsets.UTF_8), target.toString());
            String checksum = target.getRawFragment() == null ? "" : "#" + target.getRawFragment();
            link.appendReplacement(rewritten, Matcher.quoteReplacement(
                    link.group(1) + '"' + HtmlUtils.htmlEscape("../../packages/" + file + checksum) + '"'));
        }
        link.appendTail(rewritten);

        return new RewriteResult(PEP658_ATTR_PATTERN.matcher(rewritten).replaceAll(""), mappings);
    }

    private static URI resolve(URI base, String href) {
        try {
            URI target = base.resolve(href);
            return "http".equalsIgnoreCase(target.getScheme()) || "https".equalsIgnoreCase(target.getScheme())
                    ? target
                    : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** As it is written in the address, or {@code null} if the link leads to a directory. */
    private static String fileName(URI target) {
        String path = target.getRawPath();
        String file = path == null ? "" : path.substring(path.lastIndexOf('/') + 1);
        return file.isEmpty() ? null : file;
    }
}
