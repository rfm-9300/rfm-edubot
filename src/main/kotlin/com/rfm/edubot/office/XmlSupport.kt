package com.rfm.edubot.office

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** A document that is not well-formed XML, or tries something an upload must not (a DOCTYPE). */
class XmlException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** [text] as XML character data or an attribute value: markup characters escaped, characters XML 1.0 can't carry dropped. */
fun xmlEscape(text: String): String {
    val sb = StringBuilder(text.length + 8)
    for (ch in text) {
        when {
            ch == '&' -> sb.append("&amp;")
            ch == '<' -> sb.append("&lt;")
            ch == '>' -> sb.append("&gt;")
            ch == '"' -> sb.append("&quot;")
            ch.code < 0x20 && ch != '\t' && ch != '\n' && ch != '\r' -> Unit
            ch.code == 0xFFFE || ch.code == 0xFFFF -> Unit
            else -> sb.append(ch)
        }
    }
    return sb.toString()
}

/**
 * Parses XML that came from outside. A DOCTYPE is refused outright, which closes both external entities and
 * entity-expansion bombs, and nothing is fetched while parsing. Names are read as written (no namespace handling),
 * so a prefix is the reader's to ignore ([Element.elementName] below).
 */
fun parseXmlSecurely(bytes: ByteArray): Document {
    val factory = DocumentBuilderFactory.newInstance()
    // Refusing the DOCTYPE is the guard: if the parser can't promise it, nothing is read.
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
    for ((feature, value) in listOf(
        "http://xml.org/sax/features/external-general-entities" to false,
        "http://xml.org/sax/features/external-parameter-entities" to false,
        "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
    )) runCatching { factory.setFeature(feature, value) }
    runCatching { factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "") }
    runCatching { factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "") }
    factory.isXIncludeAware = false
    factory.isExpandEntityReferences = false
    factory.isNamespaceAware = false
    return try {
        val builder = factory.newDocumentBuilder()
        builder.setErrorHandler(null)
        builder.parse(ByteArrayInputStream(bytes))
    } catch (e: Exception) {
        throw XmlException("not_xml", e)
    }
}

/** The element's name without a namespace prefix (`Node.localName` is null when the parser isn't namespace-aware). */
val Element.elementName: String get() = tagName.substringAfter(':')

/** The child elements, in order. */
val Element.childElements: List<Element>
    get() {
        val out = ArrayList<Element>()
        var node: Node? = firstChild
        while (node != null) {
            if (node is Element) out.add(node)
            node = node.nextSibling
        }
        return out
    }

/** The child elements called [name]. */
fun Element.children(name: String): List<Element> = childElements.filter { it.elementName == name }

/** The first child element called [name]. */
fun Element.child(name: String): Element? = childElements.firstOrNull { it.elementName == name }

/** The trimmed text of the child called [name], null when there is none or it is empty. */
fun Element.text(name: String): String? = child(name)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
