package cn.mist.reader

import com.google.gson.*
import com.google.gson.stream.JsonReader
import com.google.gson.Strictness
import org.mozilla.javascript.CompilerEnvirons
import org.mozilla.javascript.Context
import org.mozilla.javascript.Parser
import org.mozilla.javascript.Token
import org.mozilla.javascript.ast.*
import java.io.StringReader

/**
 * Rhino is used ONLY as a parser. Its interpreter/JIT and host bindings are never created.
 * The evaluator below works exclusively with JSON values and a closed syntax whitelist.
 */
internal object SourceScriptTransform {
    const val MAX_EXPRESSION = 2048
    const val MAX_JSON = 32768
    private const val MAX_DEPTH = 24
    private const val MAX_ITEMS = 256
    private const val MAX_STRING = 4096
    private val forbidden = setOf("__proto__", "prototype", "constructor", "__defineGetter__", "__defineSetter__", "__lookupGetter__", "__lookupSetter__")

    fun evaluate(expression: String, input: String): String {
        require(expression.isNotBlank() && expression.length <= MAX_EXPRESSION) { "表达式长度超限" }
        require(input.length <= MAX_JSON) { "输入 JSON 长度超限" }
        // Bound JSON nesting before Gson recursion. Delimiters inside strings don't count.
        boundNesting(input)
        boundNesting(expression)
        val env = CompilerEnvirons().apply { languageVersion = Context.VERSION_ES6 }
        val root = Parser(env).parse("($expression\n)", "transform", 1)
        val statement = root.firstChild as? ExpressionStatement ?: error("仅支持单个表达式")
        require(statement.next == null) { "仅支持单个表达式" }
        val ast = statement.expression
        val data = JsonReader(StringReader(input)).use { reader ->
            reader.strictness = Strictness.STRICT
            val result = JsonParser.parseReader(reader)
            require(reader.peek() == com.google.gson.stream.JsonToken.END_DOCUMENT) { "输入必须是单个 JSON 值" }
            result
        }
        val budget = Budget()
        budget.validate(data)
        budget.validateAst(ast)
        val output = budget.run(ast, mapOf("input" to data), 0)
        budget.validate(output)
        return output.toString().also { require(it.length <= MAX_JSON) { "输出 JSON 长度超限" } }
    }

    private fun boundNesting(s: String) {
        var depth = 0
        var quote = '\u0000'
        var escaped = false
        for (c in s) {
            if (quote != '\u0000') {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == quote) quote = '\u0000'
            } else if (c == '"' || c == '\'') quote = c
            else if (c in "([{") { depth++; require(depth <= MAX_DEPTH) { "嵌套层数超限" } }
            else if (c in ")]}") { depth--; require(depth >= 0) { "括号不匹配" } }
        }
        require(depth == 0) { "括号不匹配" }
    }

    private class Budget {
        private var remaining = 16000
        private var encodedSize = 0
        private fun step(depth: Int) {
            require(depth <= MAX_DEPTH && --remaining >= 0) { "运行预算超限" }
        }
        private fun key(s: String): String {
            require(s.length <= MAX_STRING && s !in forbidden) { "不允许的属性" }
            return s
        }
        fun validate(value: JsonElement, depth: Int = 0) {
            if(depth == 0) encodedSize = 0
            step(depth)
            encodedSize += 4
            require(encodedSize <= MAX_JSON) { "JSON 长度超限" }
            when {
                value.isJsonObject -> {
                    require(value.asJsonObject.size() <= MAX_ITEMS) { "对象太大" }
                    value.asJsonObject.entrySet().forEach { (k,v) -> key(k); encodedSize += k.length * 6; validate(v, depth+1) }
                }
                value.isJsonArray -> {
                    require(value.asJsonArray.size() <= MAX_ITEMS) { "数组太大" }
                    value.asJsonArray.forEach { validate(it, depth+1) }
                }
                value.isJsonPrimitive && value.asJsonPrimitive.isString -> {
                    require(value.asString.length <= MAX_STRING) { "字符串太长" }; encodedSize += value.asString.length * 6
                    require(encodedSize <= MAX_JSON) { "JSON 长度超限" }
                }
                value.isJsonPrimitive && value.asJsonPrimitive.isNumber -> {
                    require(value.asDouble.isFinite()) { "非有限数字" }; encodedSize += value.asString.length
                    require(encodedSize <= MAX_JSON) { "JSON 长度超限" }
                }
            }
        }
        // Validate every branch (even unreachable expressions) before any evaluation.
        fun validateAst(n: AstNode, depth: Int = 0) {
            step(depth)
            fun check(child: AstNode) = validateAst(child, depth + 1)
            when (n) {
                is ParenthesizedExpression -> check(n.expression)
                is Name -> key(n.identifier)
                is NumberLiteral -> require(n.number.isFinite())
                is StringLiteral -> require(n.value.length <= MAX_STRING)
                is KeywordLiteral -> require(n.type in setOf(Token.NULL,Token.TRUE,Token.FALSE)) { "不支持关键字" }
                is PropertyGet -> { check(n.target); key(n.property.identifier) }
                is ElementGet -> { check(n.target); check(n.element) }
                is ArrayLiteral -> { require(n.elements.size <= MAX_ITEMS); n.elements.forEach { check(it) } }
                is ObjectLiteral -> {
                    require(n.elements.size <= MAX_ITEMS)
                    n.elements.forEach { p -> require(p.type == Token.COLON) { "仅支持普通对象字段" }; objectKey(p.left); check(p.right) }
                }
                is ConditionalExpression -> { check(n.testExpression); check(n.trueExpression); check(n.falseExpression) }
                is UnaryExpression -> { require(n.operator in setOf(Token.NOT,Token.POS,Token.NEG)) { "不支持一元运算符" };check(n.operand) }
                is InfixExpression -> { require(n.operator in operators) { "不支持运算符" }; check(n.left); check(n.right) }
                is FunctionCall -> {
                    require(n.type == Token.CALL) { "不允许构造对象" }
                    val target = n.target as? PropertyGet ?: error("不允许函数调用")
                    require(target.property.identifier in setOf("map", "filter") && n.arguments.size == 1) { "仅支持 map/filter" }
                    check(target.target)
                    val fn = n.arguments.single() as? FunctionNode ?: error("仅支持单参数箭头函数")
                    arrow(fn); check(body(fn))
                }
                else -> error("不支持该语法")
            }
        }
        private fun objectKey(n: AstNode) = key(when (n) {
            is Name -> n.identifier
            is StringLiteral -> n.value
            else -> error("仅支持文字字段名")
        })
        private fun arrow(fn: FunctionNode): String {
            require(fn.functionType == FunctionNode.ARROW_FUNCTION && fn.params.size == 1 && fn.isExpressionClosure) { "仅支持单参数表达式箭头函数" }
            val name = (fn.params.single() as? Name)?.identifier ?: error("不支持解构参数")
            require(name != "input")
            return key(name)
        }
        private fun body(fn: FunctionNode): AstNode {
            val block = fn.body as? Block ?: error("仅支持表达式箭头函数")
            val ret = block.firstChild as? ReturnStatement ?: error("仅支持表达式箭头函数")
            require(ret.next == null)
            return ret.returnValue ?: error("箭头函数没有返回值")
        }
        private fun truth(v: JsonElement): Boolean = when {
            v.isJsonNull -> false
            v.isJsonPrimitive && v.asJsonPrimitive.isBoolean -> v.asBoolean
            v.isJsonPrimitive && v.asJsonPrimitive.isNumber -> v.asDouble != 0.0
            v.isJsonPrimitive && v.asJsonPrimitive.isString -> v.asString.isNotEmpty()
            else -> true
        }
        private fun num(v: JsonElement): Double {
            require(v.isJsonPrimitive && v.asJsonPrimitive.isNumber) { "需要数字" }
            return v.asDouble
        }
        private fun number(v: Double): JsonPrimitive {
            require(v.isFinite()) { "非有限数字" }
            return JsonPrimitive(v)
        }
        private fun property(v: JsonElement, k: String): JsonElement {
            val name = key(k)
            return when {
                v.isJsonObject -> v.asJsonObject.get(name) ?: JsonNull.INSTANCE
                v.isJsonArray -> if(name=="length") JsonPrimitive(v.asJsonArray.size()) else
                    name.toIntOrNull()?.takeIf{it >= 0 && it < v.asJsonArray.size()}?.let{v.asJsonArray[it]} ?: JsonNull.INSTANCE
                v.isJsonPrimitive && v.asJsonPrimitive.isString && name=="length" -> JsonPrimitive(v.asString.length)
                else -> JsonNull.INSTANCE
            }
        }
        private fun compare(a: JsonElement,b:JsonElement):Int =
            if(a.isJsonPrimitive && b.isJsonPrimitive && a.asJsonPrimitive.isString && b.asJsonPrimitive.isString) a.asString.compareTo(b.asString)
            else num(a).compareTo(num(b))
        private fun equals(a: JsonElement,b: JsonElement):Boolean {
            require((a.isJsonPrimitive || a.isJsonNull) && (b.isJsonPrimitive || b.isJsonNull)) { "仅支持 JSON 基本值比较" }
            return a==b
        }
        fun run(n: AstNode, vars: Map<String,JsonElement>, depth: Int): JsonElement {
            step(depth)
            fun ev(child:AstNode) = run(child,vars,depth+1)
            return when(n) {
                is ParenthesizedExpression -> ev(n.expression)
                is Name -> vars[n.identifier] ?: error("未知变量")
                is NumberLiteral -> number(n.number)
                is StringLiteral -> JsonPrimitive(n.value)
                is KeywordLiteral -> when(n.type) { Token.NULL -> JsonNull.INSTANCE; Token.TRUE -> JsonPrimitive(true); else -> JsonPrimitive(false) }
                is PropertyGet -> property(ev(n.target),n.property.identifier)
                is ElementGet -> {
                    val k=ev(n.element)
                    require(k.isJsonPrimitive && (k.asJsonPrimitive.isString || k.asJsonPrimitive.isNumber)) { "索引须为字符串或数字" }
                    val name=if(k.asJsonPrimitive.isNumber) {
                        val d=k.asDouble; require(d>=0 && d<=Int.MAX_VALUE && d==d.toInt().toDouble()) { "无效索引" }; d.toInt().toString()
                    } else k.asString
                    property(ev(n.target),name)
                }
                is ArrayLiteral -> JsonArray().apply { n.elements.forEach { add(ev(it)) } }
                is ObjectLiteral -> JsonObject().apply { n.elements.forEach { add(objectKey(it.left),ev(it.right)) } }
                is ConditionalExpression -> if(truth(ev(n.testExpression)))ev(n.trueExpression) else ev(n.falseExpression)
                is UnaryExpression -> {
                    val v=ev(n.operand)
                    when(n.operator){Token.NOT->JsonPrimitive(!truth(v));Token.NEG->number(-num(v));else->number(num(v))}
                }
                is InfixExpression -> {
                    val a=ev(n.left)
                    if(n.operator==Token.AND) { if(truth(a))ev(n.right) else a }
                    else if(n.operator==Token.OR) { if(truth(a))a else ev(n.right) }
                    else {
                        val b=ev(n.right)
                        when(n.operator) {
                            Token.ADD -> if(a.isJsonPrimitive && b.isJsonPrimitive && (a.asJsonPrimitive.isString || b.asJsonPrimitive.isString)) {
                                JsonPrimitive((a.asString+b.asString).also{require(it.length<=MAX_STRING){"字符串太长"}})
                            } else number(num(a)+num(b))
                            Token.SUB -> number(num(a)-num(b))
                            Token.MUL -> number(num(a)*num(b))
                            Token.DIV -> number(num(a)/num(b))
                            Token.MOD -> number(num(a)%num(b))
                            Token.SHEQ -> JsonPrimitive(equals(a,b))
                            Token.SHNE -> JsonPrimitive(!equals(a,b))
                            Token.LT -> JsonPrimitive(compare(a,b)<0)
                            Token.LE -> JsonPrimitive(compare(a,b)<=0)
                            Token.GT -> JsonPrimitive(compare(a,b)>0)
                            Token.GE -> JsonPrimitive(compare(a,b)>=0)
                            else -> error("不支持运算符")
                        }
                    }
                }
                is FunctionCall -> {
                    val t=n.target as PropertyGet
                    val list=ev(t.target)
                    require(list.isJsonArray) { "map/filter 仅支持数组" }
                    val fn=n.arguments.single() as FunctionNode
                    val name=arrow(fn)
                    JsonArray().apply {
                        list.asJsonArray.forEach { item ->
                            val result=run(body(fn),vars + (name to item),depth+1)
                            if(t.property.identifier=="map") add(result)
                            else if(truth(result)) add(item)
                        }
                    }
                }
                else -> error("不支持该语法")
            }
        }
        companion object {
            private val operators=setOf(Token.ADD,Token.SUB,Token.MUL,Token.DIV,Token.MOD,Token.SHEQ,Token.SHNE,Token.LT,Token.LE,Token.GT,Token.GE,Token.AND,Token.OR)
        }
    }
}
