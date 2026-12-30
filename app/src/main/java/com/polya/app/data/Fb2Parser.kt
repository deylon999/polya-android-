package com.polya.app.data

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File

/** Plain FictionBook XML, without external entities or embedded images. */
object Fb2Parser {
    fun parse(file:File,fallback:String):Pair<Pair<String,String>,List<Chapter>> {
        require(file.length()<=16*1024*1024){"FB2 больше 16 МБ."}
        val paragraphs=mutableListOf<String>()
        var title="";val names=mutableListOf<String>()
        file.inputStream().use { input ->
            val x=Xml.newPullParser().apply{
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
                setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
                setInput(input,null)
            }
            var body=0;var captureDepth=0;var capture="";val buffer=StringBuilder();var root=false
            while(x.eventType!=XmlPullParser.END_DOCUMENT){
                when(x.eventType){
                    XmlPullParser.DOCDECL -> error("DTD в FB2 не поддерживается.")
                    XmlPullParser.START_TAG -> {
                        if(x.depth==1){require(x.name=="FictionBook"){"Неверный формат FB2."};root=true}
                        if(x.name=="body"&&body==0)body=x.depth
                        if(captureDepth==0 && ((body>0&&x.name in setOf("p","v","subtitle")) || (body==0&&x.name in setOf("book-title","first-name","last-name")))){
                            captureDepth=x.depth;capture=x.name;buffer.clear()
                        }
                    }
                    XmlPullParser.TEXT,XmlPullParser.CDSECT,XmlPullParser.ENTITY_REF -> if(captureDepth>0)buffer.append(x.text.orEmpty())
                    XmlPullParser.END_TAG -> {
                        if(captureDepth==x.depth){
                            val value=buffer.toString().trim()
                            if(value.isNotBlank())when(capture){
                                "book-title" -> if(title.isEmpty())title=value.take(200)
                                "first-name","last-name" -> if(names.size<4)names.add(value.take(80))
                                else -> {paragraphs.addAll(value.chunked(1800));require(paragraphs.size<=50000){"Слишком много абзацев FB2."}}
                            }
                            captureDepth=0
                        }
                        if(body==x.depth)body=0
                    }
                }
                x.nextToken()
            }
            require(root&&paragraphs.isNotEmpty()){"В FB2 не найден текст."}
        }
        val chapters=paragraphs.chunked(100).mapIndexed{i,ps->Chapter("РАЗДЕЛ ${i+1}",ps)}
        return (title.ifBlank{fallback} to names.joinToString(" ").take(160).ifBlank{"Неизвестный автор"}) to chapters
    }
}
