package com.mek.carmusic

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.xml.parsers.DocumentBuilderFactory

internal data class DavResponse(
    val href: String,
    val isDirectory: Boolean,
    val displayName: String = "",
    val size: Long = -1L,
    val lastModifiedMs: Long = 0L,
    val etag: String? = null,
    val contentType: String = "",
)

/** Secure, namespace-tolerant parser for WebDAV multistatus responses. */
internal object WebDavXml {
    fun parse(bytes: ByteArray): List<DavResponse> {
        val text = bytes.toString(Charsets.UTF_8).trimStart { it == 0xFEFF.toChar() || it.isWhitespace() }
        val upper = text.uppercase()
        require("<!DOCTYPE" !in upper && "<!ENTITY" !in upper) { "WebDAV 目录响应包含不支持的文档类型声明" }
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { isExpandEntityReferences = false }
            runCatching { isXIncludeAware = false }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        }
        val builder = factory.newDocumentBuilder().apply {
            runCatching { setEntityResolver { _, _ -> InputSource(StringReader("")) } }
        }
        val document = builder.parse(InputSource(StringReader(text)))
        val root = document.documentElement ?: return emptyList()
        val responses = ArrayList<Element>()
        collect(root, "response", responses, 0)
        return responses.mapNotNull(::readResponse)
    }

    private fun collect(element: Element, localName: String, output: MutableList<Element>, depth: Int) {
        if (depth > 64) return
        var child = element.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                val node = child as Element
                if (name(node) == localName) output += node
                else collect(node, localName, output, depth + 1)
            }
            child = child.nextSibling
        }
    }

    private fun readResponse(response: Element): DavResponse? {
        val href = children(response, "href").firstOrNull()?.textContent?.trim().orEmpty()
        if (href.isEmpty()) return null
        var found: Element? = null
        for (propstat in children(response, "propstat")) {
            val status = children(propstat, "status").firstOrNull()?.textContent.orEmpty()
            val code = Regex("\\s(\\d{3})(?:\\s|$)").find(status)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (code in 200..299) {
                found = children(propstat, "prop").firstOrNull()
                if (found != null) break
            }
        }
        if (found == null) {
            // A response-level error (for example 404 for one child) is not a usable entry.
            val ownStatus = children(response, "status").firstOrNull()?.textContent.orEmpty()
            val ownCode = Regex("\\s(\\d{3})(?:\\s|$)").find(ownStatus)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (ownCode == null || ownCode !in 200..299) return null
        }
        val prop = found
        val displayName = prop?.let { directText(it, "displayname") }.orEmpty().trim()
        val resourceType = prop?.let { firstChild(it, "resourcetype") }
        val isDirectory = resourceType != null && firstChild(resourceType, "collection") != null
        val size = prop?.let { directText(it, "getcontentlength") }?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: -1L
        val modified = prop?.let { directText(it, "getlastmodified") }?.trim()?.let(::parseDate)?.takeIf { it > 0L } ?: 0L
        val etag = prop?.let { directText(it, "getetag") }?.trim()?.takeIf { it.isNotEmpty() }
        val contentType = prop?.let { directText(it, "getcontenttype") }.orEmpty().trim()
        return DavResponse(href, isDirectory, displayName, size, modified, etag, contentType)
    }

    private fun directText(element: Element, localName: String): String? =
        children(element, localName).firstOrNull()?.textContent

    private fun firstChild(element: Element, localName: String): Element? = children(element, localName).firstOrNull()

    private fun children(element: Element, localName: String): List<Element> {
        val result = ArrayList<Element>()
        var child = element.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE && name(child as Element) == localName) result += child
            child = child.nextSibling
        }
        return result
    }

    private fun name(element: Element): String = element.localName ?: element.nodeName.substringAfter(':')

    private fun parseDate(text: String): Long {
        val parsers = listOf<() -> Instant>(
            { ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() },
            { OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant() },
            { Instant.parse(text) },
        )
        for (parse in parsers) {
            runCatching { parse() }.getOrNull()?.let { return it.toEpochMilli() }
        }
        return 0L
    }
}