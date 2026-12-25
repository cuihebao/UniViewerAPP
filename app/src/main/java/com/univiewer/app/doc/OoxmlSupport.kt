package com.univiewer.app.doc

import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.util.zip.ZipFile

data class Relationship(val id: String, val type: String, val target: String, val external: Boolean)

data class CoreProps(val title: String? = null, val creator: String? = null)

object Ooxml {
    fun readRelationships(zip: ZipFile, entryName: String, baseDir: String): Map<String, Relationship> {
        val xml = ZipSupport.readEntryText(zip, entryName) ?: return emptyMap()
        val map = HashMap<String, Relationship>()
        val p = XmlParsers.newParser()
        p.setInput(StringReader(xml))
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG && p.name == "Relationship") {
                val id = p.attrLocal("Id") ?: p.attrLocal("id") ?: continue
                val type = p.attrLocal("Type") ?: ""
                val target = p.attrLocal("Target") ?: ""
                val external = (p.attrLocal("TargetMode") ?: "").equals("External", ignoreCase = true)
                val resolved = if (external) target else ZipSupport.resolvePath(baseDir, target)
                map[id] = Relationship(id, type, resolved, external)
            }
        }
        return map
    }

    fun readCoreProps(zip: ZipFile): CoreProps {
        val xml = ZipSupport.readEntryText(zip, "docProps/core.xml") ?: return CoreProps()
        var title: String? = null
        var creator: String? = null
        val p = XmlParsers.newParser()
        p.setInput(StringReader(xml))
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG) {
                when (p.name) {
                    "title" -> if (title == null) title = p.readElementText().trim().takeIf { it.isNotEmpty() }
                    "creator" -> if (creator == null) creator = p.readElementText().trim().takeIf { it.isNotEmpty() }
                }
            }
        }
        return CoreProps(title, creator)
    }
}