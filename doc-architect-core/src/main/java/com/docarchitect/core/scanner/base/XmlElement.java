package com.docarchitect.core.scanner.base;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

/**
 * An element of an XML file, for formats where the order of different elements counts.
 *
 * @param name name without the prefix of its namespace
 * @param attributes values by name
 * @param text all text in it
 * @param children elements directly in it, in order
 */
public record XmlElement(String name, Map<String, String> attributes, String text, List<XmlElement> children) {

    /**
     * Reads a document. It can't have a document type, so it never opens other files or addresses.
     *
     * @param content XML
     * @return the root element
     * @throws IOException if the document isn't valid
     */
    public static XmlElement read(String content) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(null);
            return element(builder.parse(new InputSource(new StringReader(content.replaceFirst("^[\\s\\uFEFF]+", "")))).getDocumentElement());
        } catch (SAXException | ParserConfigurationException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    private static XmlElement element(Element element) {
        Map<String, String> attributes = new HashMap<>();
        for (int i = 0; i < element.getAttributes().getLength(); i++) {
            Node attribute = element.getAttributes().item(i);
            attributes.put(attribute.getNodeName(), attribute.getNodeValue());
        }
        List<XmlElement> children = new ArrayList<>();
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element inner) {
                children.add(element(inner));
            }
        }
        return new XmlElement(element.getTagName().substring(element.getTagName().indexOf(':') + 1), attributes,
            element.getTextContent(), children);
    }
}
