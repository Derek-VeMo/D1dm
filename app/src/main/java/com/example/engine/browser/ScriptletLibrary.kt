package com.example.engine.browser

import java.util.Locale

/**
 * Translates uBlock Origin / AdGuard / Brave `+js(...)` scriptlet directives into safe,
 * self-contained JavaScript snippets that execute before site scripts via `document_start`.
 */
object ScriptletLibrary {

    data class ParsedScriptlet(
        val rawDirective: String,
        val name: String,
        val args: List<String>
    )

    fun parseDirective(directive: String): ParsedScriptlet? {
        val inner = directive.trim()
            .removePrefix("+js(")
            .removeSuffix(")")
            .trim()
        if (inner.isBlank()) return null
        val parts = splitArgs(inner)
        if (parts.isEmpty()) return null
        val name = normalizeName(parts.first())
        val args = parts.drop(1)
        return ParsedScriptlet(
            rawDirective = directive.trim(),
            name = name,
            args = args
        )
    }

    fun buildCombinedScript(directives: List<ParsedScriptlet>): String {
        if (directives.isEmpty()) return ""
        val snippets = directives.distinctBy { it.name to it.args }
            .take(40)
            .mapNotNull(::buildSingleSnippet)
        if (snippets.isEmpty()) return ""
        return buildString {
            append("(function(){\n")
            snippets.forEach { snippet ->
                append("try{")
                append(snippet)
                append("}catch(e){}\n")
            }
            append("})();")
        }
    }

    private fun normalizeName(raw: String): String {
        val clean = raw.trim().lowercase(Locale.ROOT).removeSuffix(".js")
        return when (clean) {
            "aopr", "abort-on-property-read" -> "abort-on-property-read"
            "aopw", "abort-on-property-write" -> "abort-on-property-write"
            "acis", "abort-current-inline-script" -> "abort-current-inline-script"
            "set", "set-constant" -> "set-constant"
            "nostif", "no-settimeout-if" -> "no-settimeout-if"
            "nosiif", "no-setinterval-if" -> "no-setinterval-if"
            "ra", "remove-attr" -> "remove-attr"
            "rc", "remove-class" -> "remove-class"
            "nowebrtc" -> "nowebrtc"
            "noeval" -> "noeval"
            "json-prune", "ubo-json-prune" -> "json-prune"
            else -> clean
        }
    }

    private fun buildSingleSnippet(scriptlet: ParsedScriptlet): String? {
        return when (scriptlet.name) {
            "set-constant" -> buildSetConstant(
                propPath = scriptlet.args.getOrNull(0) ?: return null,
                rawValue = scriptlet.args.getOrNull(1) ?: "undefined"
            )
            "abort-on-property-read" -> buildAbortOnPropertyRead(
                propPath = scriptlet.args.getOrNull(0) ?: return null
            )
            "abort-on-property-write" -> buildAbortOnPropertyWrite(
                propPath = scriptlet.args.getOrNull(0) ?: return null
            )
            "abort-current-inline-script" -> buildAbortCurrentInlineScript(
                propPath = scriptlet.args.getOrNull(0) ?: return null,
                needle = scriptlet.args.getOrNull(1).orEmpty()
            )
            "no-settimeout-if" -> buildTimerIf(
                fnName = "setTimeout",
                needle = scriptlet.args.getOrNull(0).orEmpty(),
                delayMatch = scriptlet.args.getOrNull(1).orEmpty()
            )
            "no-setinterval-if" -> buildTimerIf(
                fnName = "setInterval",
                needle = scriptlet.args.getOrNull(0).orEmpty(),
                delayMatch = scriptlet.args.getOrNull(1).orEmpty()
            )
            "nowebrtc" -> """
                window.RTCPeerConnection=function(){throw new Error('Blocked');};
                window.webkitRTCPeerConnection=window.RTCPeerConnection;
            """.trimIndent()
            "noeval" -> """
                window.eval=function(){return undefined;};
            """.trimIndent()
            "remove-attr" -> buildRemoveAttr(
                attrs = scriptlet.args.getOrNull(0) ?: return null,
                selector = scriptlet.args.getOrNull(1) ?: "*"
            )
            "remove-class" -> buildRemoveClass(
                classes = scriptlet.args.getOrNull(0) ?: return null,
                selector = scriptlet.args.getOrNull(1) ?: "*"
            )
            "json-prune" -> buildJsonPrune(
                rawPaths = scriptlet.args.getOrNull(0) ?: return null
            )
            else -> null
        }
    }

    private fun buildSetConstant(propPath: String, rawValue: String): String? {
        if (!isValidPropPath(propPath)) return null
        val pathJson = jsStringLiteral(propPath)
        val valExpr = when (rawValue.trim()) {
            "true" -> "true"
            "false" -> "false"
            "null" -> "null"
            "undefined" -> "undefined"
            "noopFunc" -> "function(){}"
            "trueFunc" -> "function(){return true;}"
            "falseFunc" -> "function(){return false;}"
            "emptyObj" -> "{}"
            "emptyArr" -> "[]"
            "emptyStr", "''", "\"\"" -> "\"\""
            "0" -> "0"
            "1" -> "1"
            else -> return null
        }
        return """
            var p=$pathJson.split('.'),o=window;
            for(var i=0;i<p.length-1;i++){if(!o[p[i]]||typeof o[p[i]]!=='object')o[p[i]]={};o=o[p[i]];}
            var k=p[p.length-1];
            Object.defineProperty(o,k,{configurable:true,get:function(){return $valExpr;},set:function(){}});
        """.trimIndent()
    }

    private fun buildAbortOnPropertyRead(propPath: String): String? {
        if (!isValidPropPath(propPath)) return null
        val pathJson = jsStringLiteral(propPath)
        val tagJson = jsStringLiteral("d1dm_aopr_$propPath")
        return """
            var p=$pathJson.split('.'),o=window;
            for(var i=0;i<p.length-1;i++){if(!o[p[i]])return;o=o[p[i]];}
            var k=p[p.length-1];
            Object.defineProperty(o,k,{configurable:true,get:function(){throw new ReferenceError($tagJson);},set:function(){}});
        """.trimIndent()
    }

    private fun buildAbortOnPropertyWrite(propPath: String): String? {
        if (!isValidPropPath(propPath)) return null
        val pathJson = jsStringLiteral(propPath)
        val tagJson = jsStringLiteral("d1dm_aopw_$propPath")
        return """
            var p=$pathJson.split('.'),o=window;
            for(var i=0;i<p.length-1;i++){if(!o[p[i]])return;o=o[p[i]];}
            var k=p[p.length-1];
            Object.defineProperty(o,k,{configurable:true,get:function(){return undefined;},set:function(){throw new ReferenceError($tagJson);}});
        """.trimIndent()
    }

    private fun buildAbortCurrentInlineScript(propPath: String, needle: String): String? {
        if (!isValidPropPath(propPath)) return null
        val pathJson = jsStringLiteral(propPath)
        val needleJson = jsStringLiteral(needle)
        val tagJson = jsStringLiteral("d1dm_acis_$propPath")
        return """
            var p=$pathJson.split('.'),o=window,ndl=$needleJson;
            for(var i=0;i<p.length-1;i++){if(!o[p[i]])return;o=o[p[i]];}
            var k=p[p.length-1],cur=o[k];
            Object.defineProperty(o,k,{configurable:true,get:function(){
                var s=document.currentScript;
                if(s&&!s.src&&(!ndl||(s.textContent||'').indexOf(ndl)!==-1)){throw new ReferenceError($tagJson);}
                return cur;
            },set:function(v){cur=v;}});
        """.trimIndent()
    }

    private fun buildTimerIf(fnName: String, needle: String, delayMatch: String): String {
        val needleJson = jsStringLiteral(needle)
        val delayInt = delayMatch.toIntOrNull()
        return """
            var orig=window.$fnName,ndl=$needleJson,dTarget=${delayInt ?: -1};
            if(typeof orig==='function'){
                window.$fnName=function(cb,delay){
                    var src=typeof cb==='function'?String(cb):String(cb||'');
                    var hitNdl=!ndl||src.indexOf(ndl)!==-1;
                    var hitDelay=dTarget<0||Number(delay)===dTarget;
                    if(hitNdl&&hitDelay){return 0;}
                    return orig.apply(this,arguments);
                };
            }
        """.trimIndent()
    }

    private fun buildRemoveAttr(attrs: String, selector: String): String {
        val attrList = attrs.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        if (attrList.isEmpty()) return ""
        val attrsJson = jsStringLiteral(attrList.joinToString(","))
        val selJson = jsStringLiteral(selector)
        return """
            var list=$attrsJson.split(','),sel=$selJson;
            var run=function(){try{var els=document.querySelectorAll(sel);for(var i=0;i<els.length&&i<100;i++){for(var j=0;j<list.length;j++){els[i].removeAttribute(list[j]);}}}catch(e){}};
            if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',run);}else{run();}
        """.trimIndent()
    }

    private fun buildRemoveClass(classes: String, selector: String): String {
        val clsList = classes.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        if (clsList.isEmpty()) return ""
        val clsJson = jsStringLiteral(clsList.joinToString(","))
        val selJson = jsStringLiteral(selector)
        return """
            var list=$clsJson.split(','),sel=$selJson;
            var run=function(){try{var els=document.querySelectorAll(sel);for(var i=0;i<els.length&&i<100;i++){for(var j=0;j<list.length;j++){els[i].classList.remove(list[j]);}}}catch(e){}};
            if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',run);}else{run();}
        """.trimIndent()
    }

    private fun buildJsonPrune(rawPaths: String): String {
        val paths = rawPaths.split(Regex("""\s+""")).map { it.trim() }.filter { isValidPropPath(it) }
        if (paths.isEmpty()) return ""
        val pathsJson = jsStringLiteral(paths.joinToString(" "))
        return """
            var paths=$pathsJson.split(' '),origParse=JSON.parse;
            function prune(obj,parts){
                if(!obj||typeof obj!=='object')return;
                var cur=obj;
                for(var i=0;i<parts.length-1;i++){cur=cur[parts[i]];if(!cur||typeof cur!=='object')return;}
                if(parts[parts.length-1] in cur){delete cur[parts[parts.length-1]];}
            }
            JSON.parse=function(){
                var res=origParse.apply(this,arguments);
                if(res&&typeof res==='object'){for(var i=0;i<paths.length;i++){prune(res,paths[i].split('.'));}}
                return res;
            };
        """.trimIndent()
    }

    private fun jsStringLiteral(value: String): String = buildString(value.length + 4) {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> Unit
                '\t' -> append("\\t")
                '<' -> append("\\u003C")
                '>' -> append("\\u003E")
                else -> append(ch)
            }
        }
        append('"')
    }

    private fun isValidPropPath(path: String): Boolean {
        if (path.isBlank() || path.length > 96) return false
        return path.split('.').all { seg ->
            seg.isNotEmpty() && seg.all { it.isLetterOrDigit() || it == '_' || it == '$' }
        }
    }

    private fun splitArgs(input: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '\\' && i + 1 < input.length) {
                sb.append(input[i + 1])
                i += 2
                continue
            }
            if (ch == ',') {
                out.add(sb.toString().trim())
                sb.setLength(0)
            } else {
                sb.append(ch)
            }
            i++
        }
        if (sb.isNotEmpty()) {
            out.add(sb.toString().trim())
        }
        return out
    }
}
