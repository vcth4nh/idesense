package com.github.vcth4nh.idesense.tools

import com.github.vcth4nh.idesense.handlers.LanguageServices
import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.intelligence.ExplainSymbolTool
import com.github.vcth4nh.idesense.tools.models.ExplainSymbolResult
import com.github.vcth4nh.idesense.tools.models.FindUsagesResult
import com.github.vcth4nh.idesense.tools.navigation.FindUsagesTool
import com.github.vcth4nh.idesense.util.QualifiedNameUtil
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Platform tests for a name anchor of a class member: a field and a method with the same name
 * (#448), and a member name with a dot before the member (#447).
 */
class SymbolAnchorMemberTest : BasePlatformTestCase() {

    private val json = Json { ignoreUnknownKeys = true }

    // A JDK resolves `String`, so a parameter list has the form `(java.lang.String)`.
    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject("demo/Verifier.java", """
            package demo;
            class Verifier {
                String key;
                Verifier key(String k) { this.key = k; return this; }
                void use() { key("a"); String s = key; }
            }
        """.trimIndent())
        myFixture.addFileToProject("demo/Pair.java", """
            package demo;
            class Pair {
                String key;
                Pair key(String k) { return this; }
                Pair key(int k) { return this; }
            }
        """.trimIndent())
        myFixture.addFileToProject("demo/Greeter.java", """
            package demo;
            class Greeter { String greet() { return ""; } }
            class LoudGreeter extends Greeter { String greet() { return "!"; } }
        """.trimIndent())
        myFixture.addFileToProject("demo/Speaker.java", """
            package demo;
            class Speaker {
                void say(int n) {}
                void say(String s) {}
            }
            class LoudSpeaker extends Speaker {
                void say(int n) {}
            }
        """.trimIndent())
        myFixture.addFileToProject("demo/KVerifier.kt", """
            package demo
            class KVerifier {
                var key: String = ""
                fun key(k: String): KVerifier { key = k; return this }
                fun use() { key("a"); val s = key }
            }
        """.trimIndent())
        myFixture.addFileToProject("demo/KPlain.kt", """
            package demo
            class KPlain {
                fun go() {}
            }
        """.trimIndent())
        myFixture.addFileToProject("demo/KPair.kt", """
            package demo
            class KPair {
                var key: String = ""
                fun key(k: String): KPair { key = k; return this }
                fun key(n: Int): KPair = this
            }
        """.trimIndent())
        myFixture.addFileToProject("demo/User.java", """
            package demo;
            public record User(String name) {}
        """.trimIndent())
        myFixture.addFileToProject("demo/Tools.java", """
            package demo;
            class Saw { void cut() {} }
            class Knife { void cut() {} }
        """.trimIndent())
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    /** The message of the candidates result of ide_explain_symbol for [symbol]. */
    private fun messageOf(symbol: String): String = runBlocking {
        val result = ExplainSymbolTool().execute(project, buildJsonObject { put("symbol", symbol) })
        val body = json.decodeFromString<ExplainSymbolResult>((result.content.single() as ContentBlock.Text).text)
        assertNotNull("A candidates result: ${body.message}", body.candidates)
        body.message!!
    }

    private fun ambiguousMessage(symbol: String, matches: Int) =
        "Ambiguous symbol '$symbol': $matches matches. Pass the qualifiedName of one candidate, or its file/line/column position."

    private fun noSelectionSentence(qualifiedName: String) =
        " The qualifiedName '$qualifiedName' does not select one candidate: pass the position of the chosen candidate, " +
            "or for a Java or Kotlin method its name with the Java parameter types " +
            "(e.g. demo.Quirks#parse(java.lang.String, int); a method with no parameters ends with ())."

    /** The result of the resolver as text: the kind, the printed qualified name and the line of each element. */
    private fun resolve(symbol: String): String = ReadAction.compute<String, Throwable> {
        when (val resolution = SymbolAnchorResolver.resolve(project, symbol)) {
            is SymbolResolution.Resolved -> "Resolved ${describe(resolution.element)}"
            is SymbolResolution.Ambiguous ->
                "Ambiguous " + resolution.candidates.map { "${it.kind} ${it.qualifiedName} line ${it.line}" }.sorted()
            is SymbolResolution.SearchLocation -> "SearchLocation ${resolution.language}"
            SymbolResolution.NotFound -> "NotFound"
        }
    }

    private fun describe(element: PsiElement): String {
        val document = PsiDocumentManager.getInstance(project).getDocument(element.containingFile)!!
        val line = document.getLineNumber(element.textOffset) + 1
        return "${LanguageServices.getKind(element)} ${QualifiedNameUtil.getQualifiedName(element)} line $line"
    }

    // (a) A parameter list selects the method, not the field with the same name (#448).
    fun testANameWithAParameterListSelectsTheMethodAndNotTheField() {
        assertEquals("Resolved METHOD demo.Verifier#key line 4", resolve("demo.Verifier#key(java.lang.String)"))
    }

    // The provider compares the parameter list with the text after the name. When no method has
    // that list, it selects no method.
    fun testAParameterListThatNoMethodHasFindsNothing() {
        assertEquals("NotFound", resolve("demo.Verifier#key(int)"))
    }

    // (b) A name with no parameter list that a field and a method share lists both (#448).
    fun testANameThatAFieldAndAMethodShareGivesBothAsCandidates() {
        assertEquals(
            "Ambiguous [FIELD demo.Verifier#key line 3, METHOD demo.Verifier#key line 4]",
            resolve("demo.Verifier#key"),
        )
    }

    // (c) With a field and two overloads, each parameter list selects its overload.
    fun testEachParameterListSelectsItsOverloadNextToAFieldWithTheSameName() {
        assertEquals("Resolved METHOD demo.Pair#key(java.lang.String) line 4", resolve("demo.Pair#key(java.lang.String)"))
        assertEquals("Resolved METHOD demo.Pair#key(int) line 5", resolve("demo.Pair#key(int)"))
        assertEquals("NotFound", resolve("demo.Pair#key(long)"))
        assertEquals(
            "Ambiguous [FIELD demo.Pair#key line 3, METHOD demo.Pair#key(int) line 5, METHOD demo.Pair#key(java.lang.String) line 4]",
            resolve("demo.Pair#key"),
        )
    }

    // (d) A dot before the member selects the member of that class, not of another class whose
    // name contains the class name (#447).
    fun testADottedMemberNameSelectsTheMemberOfItsClass() {
        assertEquals("Resolved METHOD demo.Greeter#greet line 2", resolve("demo.Greeter.greet"))
    }

    // (e) The dotted name of an overloaded method lists the overloads of its class only (#447).
    fun testADottedNameOfAnOverloadedMethodListsTheOverloadsOfItsClassOnly() {
        assertEquals(
            "Ambiguous [METHOD demo.Speaker#say(int) line 3, METHOD demo.Speaker#say(java.lang.String) line 4]",
            resolve("demo.Speaker.say"),
        )
    }

    // The dotted name of a field and a method with the same name lists both.
    fun testADottedNameThatAFieldAndAMethodShareGivesBothAsCandidates() {
        assertEquals(
            "Ambiguous [FIELD demo.Verifier#key line 3, METHOD demo.Verifier#key line 4]",
            resolve("demo.Verifier.key"),
        )
    }

    // The candidates have the same qualifiedName, so the message names the position (#448).
    fun testCandidatesWithTheSameQualifiedNamePointToThePosition() {
        assertEquals(
            "Ambiguous symbol 'demo.Verifier#key': 2 matches. Pass the qualifiedName of one candidate, or its " +
                "file/line/column position. The qualifiedName 'demo.Verifier#key' does not select one candidate: " +
                "pass the position of the chosen candidate, or for a Java or Kotlin method its name with the Java " +
                "parameter types (e.g. demo.Quirks#parse(java.lang.String, int); a method with no parameters ends with ()).",
            messageOf("demo.Verifier#key"),
        )
    }

    // The field prints as the text of the call, which gives this list again (#448).
    fun testACandidateWhoseNameIsTheTextPointsToThePosition() {
        assertEquals(ambiguousMessage("demo.Pair#key", 3) + noSelectionSentence("demo.Pair#key"), messageOf("demo.Pair#key"))
    }

    fun testADottedNameWithCandidatesOfOneNamePointsToThePosition() {
        assertEquals(ambiguousMessage("demo.Verifier.key", 2) + noSelectionSentence("demo.Verifier#key"), messageOf("demo.Verifier.key"))
    }

    // Each candidate has its own name, which selects it.
    fun testCandidatesWithOtherNamesGetNoPositionSentence() {
        assertEquals(ambiguousMessage("cut", 2), messageOf("cut"))
    }

    // (f) The usages of the method are the calls, not the reads and writes of the field (#448).
    fun testFindUsagesWithAParameterListReturnsTheCallsOfTheMethod() = runBlocking {
        val result = FindUsagesTool().execute(project, buildJsonObject { put("symbol", "demo.Verifier#key(java.lang.String)") })
        val text = (result.content.single() as ContentBlock.Text).text
        assertFalse(text, result.isError)

        val usages = json.decodeFromString<FindUsagesResult>(text).usages
        assertEquals(text, listOf("demo/Verifier.java:5:18"), usages.map { "${it.file}:${it.line}:${it.column}" })
    }

    // Kotlin: a property and a function with the same name. The Java provider finds the backing
    // field of the property for both names.
    fun testKotlinNameThatAPropertyAndAFunctionShareGivesBothAsCandidates() {
        assertEquals(
            "Ambiguous [FUNCTION demo.KVerifier#key line 4, PROPERTY demo.KVerifier#getKey line 3]",
            resolve("demo.KVerifier#key"),
        )
    }

    // The function prints as `demo.KVerifier#key`, which also names the property: the message
    // names the position.
    fun testKotlinCandidateWhoseNameIsTheTextPointsToThePosition() {
        assertEquals(ambiguousMessage("demo.KVerifier#key", 2) + noSelectionSentence("demo.KVerifier#key"), messageOf("demo.KVerifier#key"))
    }

    // The light class of a Kotlin class has a Java method for the function, with the parameter
    // list `(java.lang.String)`.
    fun testKotlinNameWithAParameterListSelectsTheFunction() {
        assertEquals("Resolved FUNCTION demo.KVerifier#key line 4", resolve("demo.KVerifier#key(java.lang.String)"))
    }

    // The tools print overloaded Kotlin functions with the Java parameter list. Each printed name
    // selects its function, also next to a property with the same name.
    fun testEachPrintedNameOfAKotlinOverloadSelectsItsFunction() {
        assertEquals(
            "Ambiguous [FUNCTION demo.KPair#key(int) line 5, FUNCTION demo.KPair#key(java.lang.String) line 4, PROPERTY demo.KPair#getKey line 3]",
            resolve("demo.KPair#key"),
        )
        assertEquals("Resolved FUNCTION demo.KPair#key(java.lang.String) line 4", resolve("demo.KPair#key(java.lang.String)"))
        assertEquals("Resolved FUNCTION demo.KPair#key(int) line 5", resolve("demo.KPair#key(int)"))
    }

    // The accessor of a record component is a light method that leads to the component. Both
    // names give the component, as before #448.
    fun testARecordAccessorNameGivesTheRecordComponent() {
        assertEquals("Resolved RECORD_COMPONENT demo.User#name line 2", resolve("demo.User#name()"))
        assertEquals("Resolved RECORD_COMPONENT demo.User#name line 2", resolve("demo.User#name"))
    }

    // The default constructor of a Kotlin class with no constructor in the source leads to the class.
    fun testKotlinDefaultConstructorNameStillSelectsTheClass() {
        assertEquals("Resolved CLASS demo.KPlain line 2", resolve("demo.KPlain#KPlain()"))
    }

    // The printed name of the property names its getter, which no function shares.
    fun testKotlinPropertyIsSelectedByItsPrintedName() {
        assertEquals("Resolved PROPERTY demo.KVerifier#getKey line 3", resolve("demo.KVerifier#getKey"))
    }

    // The printed name of the property ends with the name of its getter, not with `key`. The
    // second comparison of #447 compares the class part, so the property stays.
    fun testKotlinDottedNameThatAPropertyAndAFunctionShareGivesBothAsCandidates() {
        assertEquals(
            "Ambiguous [FUNCTION demo.KVerifier#key line 4, PROPERTY demo.KVerifier#getKey line 3]",
            resolve("demo.KVerifier.key"),
        )
    }
}
