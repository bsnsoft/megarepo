package de.bsnsoft.megarepo.format.pypi.simple;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;

class PypiProxyUrlRewriterTest {

    private final PypiProxyUrlRewriter rewriter = new PypiProxyUrlRewriter();

    @ParameterizedTest(name = "{0}")
    @DisplayName("a link leads through MegaRepo, wherever the index keeps its files")
    @CsvSource(textBlock = """
            pypi.org,       https://files.pythonhosted.org/packages/ab/cd/tool-1.0.whl, https://pypi.org/simple/tool,             https://files.pythonhosted.org/packages/ab/cd/tool-1.0.whl
            pypiserver,     /packages/tool-1.0.whl,                                     http://pypi.lan:8080/simple/tool,         http://pypi.lan:8080/packages/tool-1.0.whl
            Nexus,          ../../packages/tool/1.0/tool-1.0.whl,                       https://nexus/repository/py/simple/tool,  https://nexus/repository/py/packages/tool/1.0/tool-1.0.whl
            devpi,          ../../+f/1a2/b3c/tool-1.0.whl,                              https://devpi/root/pypi/+simple/tool/,    https://devpi/root/pypi/+f/1a2/b3c/tool-1.0.whl
            beside the page, tool-1.0.whl,                                              https://index/simple/tool,                https://index/simple/tool/tool-1.0.whl
            """)
    void links(String index, String href, String page, String upstream) {
        var result = rewriter.rewrite("<a href=\"" + href + "#sha256=12ab\" data-requires-python=\"&gt;=3\">tool</a>", page);

        assertThat(result.rewrittenHtml())
                .isEqualTo("<a href=\"../../packages/tool-1.0.whl#sha256=12ab\" data-requires-python=\"&gt;=3\">tool</a>");
        assertThat(result.urlMappings()).containsExactly(entry("tool-1.0.whl", upstream + "#sha256=12ab"));
    }

    /** The name of the file has a plus sign, whichever way the link is written. */
    @Test
    void localVersion() {
        var result = rewriter.rewrite(
                "<a data-core-metadata=\"true\" href='/whl/cu121/torch-2.4%2Bcu121-cp312.whl'>torch</a>",
                "https://download.pytorch.org/whl/cu121/torch");

        assertThat(result.rewrittenHtml()).isEqualTo("<a href=\"../../packages/torch-2.4%2Bcu121-cp312.whl\">torch</a>");
        assertThat(result.urlMappings()).containsExactly(entry(
                "torch-2.4+cu121-cp312.whl",
                "https://download.pytorch.org/whl/cu121/torch-2.4%2Bcu121-cp312.whl"));
    }

    @Test
    void leavesAloneWhatIsNoFile() {
        String page = "<a href=\"mailto:admin@example.com\">Help</a> <a href=\"https://pypi.org/\">PyPI</a>"
                + " <a href=\"http://[broken\">x</a> <link href=\"/style.css\">";

        var result = rewriter.rewrite(page, "https://pypi.org/simple/tool");

        assertThat(result.rewrittenHtml()).isEqualTo(page);
        assertThat(result.urlMappings()).isEmpty();
    }
}
