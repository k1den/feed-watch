package local.feedwatch;

import org.springframework.stereotype.Component;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

@Component
class FeedParser {
    static final int MAX_OFFERS = 10_000;

    Map<String, Offer> parse(byte[] xml) throws FeedProblem {
        var factory = DocumentBuilderFactory.newDefaultNSInstance();
        try {
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setAttribute("jdk.xml.maxElementDepth", 128);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            var root = builder.parse(new ByteArrayInputStream(xml)).getDocumentElement();
            return switch (root.getLocalName()) {
                case "yml_catalog" -> read(required(required(root, "shop"), "offers"), "id", "picture");
                case "realty-feed" -> read(root, "internal-id", "image");
                default -> throw invalid("Неизвестный корневой элемент XML.");
            };
        } catch (ParserConfigurationException ex) {
            throw new IllegalStateException("Cannot configure the XML parser", ex);
        } catch (SAXException | IOException ex) {
            throw invalid("XML повреждён или содержит запрещённую конструкцию.");
        }
    }

    private Map<String, Offer> read(Element container, String idAttribute, String photoTag) throws FeedProblem {
        var offers = new LinkedHashMap<String, Offer>();
        for (var element : children(container, "offer")) {
            if (offers.size() == MAX_OFFERS) {
                throw new FeedProblem(FeedStatus.LIMIT, "Превышен лимит в 10 000 объявлений.");
            }
            String id = element.getAttribute(idAttribute).strip();
            if (id.isEmpty() || offers.containsKey(id)) {
                throw invalid("Найден пустой или повторяющийся ID объявления.");
            }
            var photos = new LinkedHashSet<String>();
            for (var photo : children(element, photoTag)) {
                String url = photo.getTextContent().strip();
                if (!url.isEmpty()) {
                    photos.add(url);
                }
            }
            offers.put(id, new Offer(id, value(element, "name"), value(element, "url"), List.copyOf(photos)));
        }
        if (offers.isEmpty()) {
            throw new FeedProblem(FeedStatus.EMPTY, "Выгрузка не содержит объявлений. Сравнение пропущено.");
        }
        return offers;
    }

    private static Element required(Element parent, String name) throws FeedProblem {
        var matches = children(parent, name);
        if (matches.size() != 1) {
            throw invalid("Нарушена ожидаемая структура YML.");
        }
        return matches.getFirst();
    }

    private static String value(Element parent, String name) {
        var matches = children(parent, name);
        return matches.isEmpty() ? "" : matches.getFirst().getTextContent().strip();
    }

    private static List<Element> children(Element parent, String name) {
        var matches = new ArrayList<Element>();
        for (var child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && name.equals(element.getLocalName())
                && java.util.Objects.equals(parent.getNamespaceURI(), element.getNamespaceURI())) {
                matches.add(element);
            }
        }
        return matches;
    }

    private static FeedProblem invalid(String message) {
        return new FeedProblem(FeedStatus.INVALID_XML, message);
    }
}
