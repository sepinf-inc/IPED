package iped.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.w3c.dom.Document;

public class XMLUtilTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static Document parse(String xml) throws Exception {
        return XMLUtil.newNonNSDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    private static Document plainParse(String xml) throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void testSameDomOfThePlainFactory() throws Exception {
        String xml = "<?xml version=\"1.0\"?>\n<!DOCTYPE root [<!ENTITY name \"entity value\">]>\n"
                + "<root xmlns=\"urn:a\" xmlns:p=\"urn:b\"><p:item p:attr=\"1\">text &name; &amp; &#233;</p:item>"
                + "<item><![CDATA[<cdata>]]></item></root>";
        Document expected = plainParse(xml);
        Document doc = parse(xml);

        assertEquals("text entity value & \u00e9<cdata>", doc.getDocumentElement().getTextContent());
        assertEquals(expected.getDocumentElement().getTextContent(), doc.getDocumentElement().getTextContent());
        // not namespace aware: elements are found by their qualified name
        assertEquals(1, doc.getElementsByTagName("p:item").getLength());
        assertEquals(1, doc.getElementsByTagName("item").getLength());
        assertNull(doc.getDocumentElement().getLocalName());
        assertEquals("1", XMLUtil.getFirstElement(doc.getDocumentElement(), "p:item").getAttribute("p:attr"));
    }

    @Test
    public void testPrefixNotDeclared() throws Exception {
        Document doc = parse("<root><p:item>text</p:item></root>");
        assertEquals(1, doc.getElementsByTagName("p:item").getLength());
        assertEquals("text", doc.getDocumentElement().getTextContent());
    }

    @Test
    public void testDoctypeIsAccepted() throws Exception {
        assertEquals("text", parse("<!DOCTYPE root><root>text</root>").getDocumentElement().getTextContent());
    }

    @Test
    public void testExternalDtdIsNotLoaded() throws Exception {
        File missing = new File(folder.getRoot(), "missing.dtd");
        Document doc = parse("<!DOCTYPE root PUBLIC \"-//TEST//DTD TEST//EN\" \"" + missing.toURI() + "\"><root>text</root>");
        assertEquals("text", doc.getDocumentElement().getTextContent());
    }

    @Test
    public void testExternalEntityIsNotLoaded() throws Exception {
        File secret = folder.newFile("secret.txt");
        Files.write(secret.toPath(), "content of another file".getBytes(StandardCharsets.UTF_8));
        Document doc = parse("<!DOCTYPE root [<!ENTITY ext SYSTEM \"" + secret.toURI() + "\">]><root>before &ext; after</root>");
        assertEquals("before  after", doc.getDocumentElement().getTextContent());
    }
}
