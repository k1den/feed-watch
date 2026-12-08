package local.feedwatch;

import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FeedParserTest {
    private final FeedParser parser = new FeedParser();

    @Test
    void parsesNamespacedRealtyInDeclaredEncodingAndDeduplicatesPhotos() throws Exception {
        String xml = """
            <?xml version="1.0" encoding="windows-1251"?>
            <r:realty-feed xmlns:r="urn:realty">
              <r:offer internal-id="001">
                <r:name>Садовый дом</r:name>
                <r:url>https://listings.example.org/001</r:url>
                <r:image>https://photos.example.org/a.jpg</r:image>
                <r:image>https://photos.example.org/b.jpg</r:image>
                <r:image>https://photos.example.org/a.jpg</r:image>
              </r:offer>
            </r:realty-feed>
            """;
        var offers = parser.parse(xml.getBytes(Charset.forName("windows-1251")));
        assertThat(offers).containsOnlyKeys("001");
        var offer = offers.get("001");
        assertThat(offer.title()).isEqualTo("Садовый дом");
        assertThat(offer.url()).isEqualTo("https://listings.example.org/001");
        assertThat(offer.photos()).containsExactly("https://photos.example.org/a.jpg", "https://photos.example.org/b.jpg");
    }

    @Test
    void parsesYml() throws Exception {
        var offer = parse("""
            <yml_catalog><shop><offers><offer id="л-02"><name>Квартира</name>
              <picture>a.png</picture><picture>b.png</picture>
            </offer></offers></shop></yml_catalog>
            """, "л-02");
        assertThat(offer.title()).isEqualTo("Квартира");
        assertThat(offer.photos()).containsExactly("a.png", "b.png");
    }

    @Test
    void rejectsMalformedUnexpectedDuplicateAndEmptyXml() {
        for (String invalid : new String[] {
            "<realty-feed><offer internal-id='a'>", "<html><body>503</body></html>", "<yml_catalog><shop/></yml_catalog>",
            "<realty-feed><offer internal-id=' '/></realty-feed>",
            "<realty-feed><offer internal-id='a'/><offer internal-id='a'/></realty-feed>"
        }) {
            assertThat(fails(invalid).status).isEqualTo(FeedStatus.INVALID_XML);
        }
        assertThat(fails("<realty-feed/>").status).isEqualTo(FeedStatus.EMPTY);
        assertThat(fails("<yml_catalog><shop><offers/></shop></yml_catalog>").status).isEqualTo(FeedStatus.EMPTY);
    }

    @Test
    void rejectsDtdAndExternalEntities() {
        assertThat(fails("""
            <!DOCTYPE realty-feed [<!ENTITY ext SYSTEM "https://entities.example.org/blocked">]>
            <realty-feed><offer internal-id="a"><name>&ext;</name></offer></realty-feed>
            """).status).isEqualTo(FeedStatus.INVALID_XML);
    }

    @Test
    void enforcesOfferLimit() {
        var xml = new StringBuilder("<realty-feed>");
        for (int i = 0; i <= FeedParser.MAX_OFFERS; i++) {
            xml.append("<offer internal-id='").append(i).append("'/>");
        }
        assertThat(fails(xml.append("</realty-feed>").toString()).status).isEqualTo(FeedStatus.LIMIT);
    }

    private FeedProblem fails(String xml) {
        return assertThrows(FeedProblem.class, () -> parser.parse(xml.getBytes(StandardCharsets.UTF_8)));
    }

    private Offer parse(String xml, String id) throws FeedProblem {
        return parser.parse(xml.getBytes(StandardCharsets.UTF_8)).get(id);
    }
}
