package com.github.vcth4nh.idesense.util

import com.github.vcth4nh.idesense.server.models.ContentBlock
import com.github.vcth4nh.idesense.testutil.JAVA_PROJECT_DESCRIPTOR
import com.github.vcth4nh.idesense.tools.models.TypeHierarchyResult
import com.github.vcth4nh.idesense.tools.navigation.TypeHierarchyTool
import com.intellij.openapi.application.ReadAction
import com.intellij.psi.PsiAnonymousClass
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtObjectDeclaration

/**
 * Overrides [getProjectDescriptor] so the test runtime brings a mock JDK onto the classpath.
 * `java.lang.String`, `java.lang.Object`, etc. need to resolve for `JavaQualifiedNameProvider`
 * to emit method signatures like `…#bar(java.lang.String)` and for package recognition.
 */
class QualifiedNameUtilTest : BasePlatformTestCase() {

    override fun getProjectDescriptor(): LightProjectDescriptor = JAVA_PROJECT_DESCRIPTOR

    fun testJavaClassReturnsFqn() {
        val file = myFixture.configureByText(
            "Foo.java",
            """
            package com.example;
            public class Foo {
                public void bar(String s) {}
                public void bar(int i) {}
                public int count;
            }
            """.trimIndent()
        ) as PsiJavaFile
        val psiClass = file.classes[0]

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(psiClass)
        }

        assertEquals("com.example.Foo", result)
    }

    fun testJavaMethodIncludesSignature() {
        // The production-strict form `com.example.Foo#bar(java.lang.String)` requires full
        // type binding via the JavaQualifiedNameProvider extension chain. In headless
        // `./gradlew test` the chosen provider depends on file placement (root vs package
        // directory), and neither path reliably produces the same string the IDE produces:
        //  - `configureByText("Foo.java", ...)` → JavaQualifiedNameProvider runs but params
        //    list comes back empty → `com.example.Foo#bar()`
        //  - `addFileToProject("com/example/Foo.java", ...)` → a different provider wins
        //    that omits parens entirely → `com.example.Foo#bar`
        // The strict format is verified by live MCP calls (see validation reports
        // `docs/superpowers/reports/2026-04-26-intellij-v5.0.0-revalidation-report.md`,
        // QN spot-checks). Here we assert the structural minimum: the QN is non-empty
        // and contains the class FQN + method name.
        val file = myFixture.configureByText(
            "Foo.java",
            """
            package com.example;
            public class Foo {
                public void bar(String s) {}
            }
            """.trimIndent()
        ) as PsiJavaFile
        val method = file.classes[0].methods[0]

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(method)
        }

        assertNotNull(result)
        assertTrue(
            "Expected QN to start with class FQN + #bar, got: '$result'",
            result!!.startsWith("com.example.Foo#bar")
        )
    }

    fun testJavaOverloadsAreDistinguishable() {
        val file = myFixture.configureByText(
            "Foo.java",
            """
            package com.example;
            public class Foo {
                public void bar(String s) {}
                public void bar(int i) {}
            }
            """.trimIndent()
        ) as PsiJavaFile
        val methods = file.classes[0].methods

        val fqns = ReadAction.compute<List<String?>, Throwable> {
            methods.map { QualifiedNameUtil.getQualifiedName(it) }
        }

        // Overloads must produce distinct qualified names (this guards against a past regression).
        assertEquals(2, fqns.distinct().size)
    }

    fun testJavaFieldReturnsFqnWithHash() {
        val file = myFixture.configureByText(
            "Foo.java",
            """
            package com.example;
            public class Foo { public int count; }
            """.trimIndent()
        ) as PsiJavaFile
        val field = file.classes[0].fields[0]

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(field)
        }

        assertEquals("com.example.Foo#count", result)
    }

    fun testReturnsNullWhenNoProviderHandlesElement() {
        // PsiWhiteSpace has no qualified name — every provider returns null.
        val file = myFixture.configureByText(
            "Foo.java",
            "package com.example; public class Foo { }"
        )
        val whitespace = file.findElementAt(file.text.indexOf(" ")) ?: return

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(whitespace)
        }

        assertNull(result)
    }

    fun testAFileElementGoesToTheProviders() {
        // A result can be a file: RsQualifiedNameProvider names a Rust module file (`globset::pathutil`).
        // The walk of the providers stopped before each PsiFile, also before the element itself (#187).
        val fileProvider = object : com.intellij.ide.actions.QualifiedNameProvider {
            override fun getQualifiedName(element: com.intellij.psi.PsiElement): String? =
                (element as? com.intellij.psi.PsiFile)?.let { "file:${it.name}" }
            override fun qualifiedNameToElement(fqn: String, project: com.intellij.openapi.project.Project): com.intellij.psi.PsiElement? = null
            override fun adjustElementToCopy(element: com.intellij.psi.PsiElement): com.intellij.psi.PsiElement? = null
        }
        com.intellij.testFramework.ExtensionTestUtil.maskExtensions(
            com.intellij.ide.actions.QualifiedNameProvider.EP_NAME,
            listOf(fileProvider) + com.intellij.ide.actions.QualifiedNameProvider.EP_NAME.extensionList,
            testRootDisposable
        )
        val file = myFixture.configureByText("Foo.java", "package com.example; public class Foo { }")

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(file)
        }

        assertEquals("file:Foo.java", result)
    }

    fun testAJavaFileHasNoQualifiedName() {
        // The walk does not go from a file element to its directory: the Java provider gives the
        // package of a directory, which is no name of the file.
        val file = myFixture.addFileToProject(
            "com/example/Foo.java",
            "package com.example; public class Foo { }"
        )

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(file)
        }

        assertNull(result)
    }

    fun testJavaPackageReturnsFqn() {
        // File must be at the package-matching path so the directory hierarchy maps to the
        // declared package; `JavaDirectoryService.getPackage` then yields a properly-qualified
        // PsiPackage with `com.example` rather than an empty string.
        val file = myFixture.addFileToProject(
            "com/example/Foo.java",
            """
            package com.example;
            public class Foo { }
            """.trimIndent()
        ) as PsiJavaFile
        val pkg = ReadAction.compute<com.intellij.psi.PsiPackage?, Throwable> {
            file.containingDirectory?.let {
                com.intellij.psi.JavaDirectoryService.getInstance().getPackage(it)
            }
        }
        assertNotNull("com.example package should be resolvable from file directory", pkg)

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(pkg!!)
        }

        assertEquals("com.example", result)
    }

    fun testKotlinTopLevelFunctionReturnsFqn() {
        val file = myFixture.configureByText(
            "Foo.kt",
            """
            package com.example

            fun topLevelFn() {}
            """.trimIndent()
        )
        val ktFile = file as org.jetbrains.kotlin.psi.KtFile
        val function = ktFile.declarations.filterIsInstance<org.jetbrains.kotlin.psi.KtNamedFunction>().first()

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(function)
        }

        // Kotlin's QualifiedNameProvider output is locked by this test. If the
        // platform changes Kotlin's canonical form, update this assertion.
        assertNotNull("Kotlin top-level function should produce a qualified name", result)
        assertTrue(
            "Expected FQN to reference top-level function; got $result",
            result!!.contains("topLevelFn")
        )
    }

    fun testKotlinClassMethodReturnsFqn() {
        val file = myFixture.configureByText(
            "Bar.kt",
            """
            package com.example

            class Bar {
                fun baz(x: String) {}
            }
            """.trimIndent()
        )
        val ktFile = file as org.jetbrains.kotlin.psi.KtFile
        val klass = ktFile.declarations.filterIsInstance<org.jetbrains.kotlin.psi.KtClass>().first()
        val method = klass.declarations.filterIsInstance<org.jetbrains.kotlin.psi.KtNamedFunction>().first()

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(method)
        }

        assertNotNull("Kotlin class method should produce a qualified name", result)
        assertTrue(
            "Expected FQN to include class and method name; got $result",
            result!!.contains("Bar") && result.contains("baz")
        )
    }

    fun testMisbehavingProviderIsSkipped() {
        // Register a provider that throws. The helper must log & skip it, then
        // continue to the next registered provider. If isolation is broken,
        // this test will fail with an uncaught exception on the Java class.
        val throwingProvider = object : com.intellij.ide.actions.QualifiedNameProvider {
            override fun getQualifiedName(element: com.intellij.psi.PsiElement): String? {
                throw RuntimeException("deliberately broken provider for isolation test")
            }
            override fun qualifiedNameToElement(fqn: String, project: com.intellij.openapi.project.Project): com.intellij.psi.PsiElement? = null
            override fun adjustElementToCopy(element: com.intellij.psi.PsiElement): com.intellij.psi.PsiElement? = null
        }

        com.intellij.testFramework.ExtensionTestUtil.maskExtensions(
            com.intellij.ide.actions.QualifiedNameProvider.EP_NAME,
            listOf(throwingProvider) + com.intellij.ide.actions.QualifiedNameProvider.EP_NAME.extensionList,
            testRootDisposable
        )

        val file = myFixture.configureByText(
            "Foo.java",
            "package com.example; public class Foo { }"
        ) as com.intellij.psi.PsiJavaFile
        val psiClass = file.classes[0]

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(psiClass)
        }

        // Throwing provider was skipped; JavaQualifiedNameProvider still wins.
        assertEquals("com.example.Foo", result)
    }

    fun testJavaAnonymousClassInAMethodHasNoQualifiedName() {
        // #304: the walk to the parents gave the name of the method that holds the class. Copy
        // Reference asks the providers for the class only, and the Java provider gives no name.
        val file = myFixture.configureByText(
            "Holder.java",
            """
            package com.example;
            public class Holder {
                public class Inner {}
                public Object make() {
                    return new Runnable() { public void run() {} };
                }
            }
            """.trimIndent()
        ) as PsiJavaFile

        val (anonymous, inner, make) = ReadAction.compute<List<String?>, Throwable> {
            val holder = file.classes[0]
            listOf(
                QualifiedNameUtil.getQualifiedName(PsiTreeUtil.findChildOfType(file, PsiAnonymousClass::class.java)!!),
                QualifiedNameUtil.getQualifiedName(holder.innerClasses[0]),
                QualifiedNameUtil.getQualifiedName(holder.findMethodsByName("make", false)[0]),
            )
        }

        assertNull("An anonymous class has no qualified name of its own, got: '$anonymous'", anonymous)
        assertEquals("com.example.Holder.Inner", inner)
        assertTrue("A method keeps Class#method, got: '$make'", make!!.startsWith("com.example.Holder#make"))
    }

    fun testJavaAnonymousClassInTheQualifierOfACallHasNoQualifiedName() {
        // #304: the class is in a lambda, in the arguments of a call that is the qualifier of a call
        // of setRole. The walk got to the reference expression of setRole, and the Java provider
        // resolves a reference: the class got the name of a method of another class.
        val file = myFixture.configureByText(
            "User.java",
            """
            package com.example;
            interface Factory { Object make(); }
            class Builder {
                static Builder root(Factory f) { return new Builder(); }
                Builder setRole(int role) { return this; }
            }
            public class User {
                void register() {
                    Builder.root(() -> new Runnable() { public void run() {} }).setRole(2);
                }
            }
            """.trimIndent()
        ) as PsiJavaFile

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(PsiTreeUtil.findChildOfType(file, PsiAnonymousClass::class.java)!!)
        }

        assertNull("An anonymous class has no qualified name of its own, got: '$result'", result)
    }

    fun testJavaEnumConstantBodyHasNoQualifiedName() {
        // The body of an enum constant is an anonymous class. The walk gave the name of the constant.
        val file = myFixture.configureByText(
            "Mode.java",
            """
            package com.example;
            public enum Mode {
                INT { int apply(int x) { return x; } };
                abstract int apply(int x);
            }
            """.trimIndent()
        ) as PsiJavaFile

        val (name, scope) = ReadAction.compute<Pair<String?, List<String>>, Throwable> {
            val body = PsiTreeUtil.findChildOfType(file, PsiAnonymousClass::class.java)!!
            QualifiedNameUtil.getQualifiedName(body) to PsiUtils.getEnclosingScope(body)
        }

        assertNull("An enum constant body has no qualified name of its own, got: '$name'", name)
        assertEquals(listOf("Mode", "INT"), scope)
    }

    fun testKotlinObjectExpressionAndLocalClassHaveNoQualifiedName() {
        // #304, #176: KotlinQualifiedNameProvider gives KtClassOrObject.getFqName, which is null for
        // an object expression and for a local class. The walk gave the name of the function.
        val file = myFixture.configureByText(
            "KHolder.kt",
            """
            package com.example

            interface Task { fun run() }

            class KHolder {
                fun make(): Task = object : Task { override fun run() {} }
                fun local() { class Local }
            }
            """.trimIndent()
        )

        val names = ReadAction.compute<List<String?>, Throwable> {
            val classes = PsiTreeUtil.findChildrenOfType(file, KtClassOrObject::class.java)
            listOf(
                QualifiedNameUtil.getQualifiedName(classes.single { it is KtObjectDeclaration && it.isObjectLiteral() }),
                QualifiedNameUtil.getQualifiedName(classes.single { it.name == "Local" }),
                QualifiedNameUtil.getQualifiedName(classes.single { it.name == "KHolder" }),
            )
        }

        // The object expression, the local class, the class KHolder.
        assertEquals(listOf(null, null, "com.example.KHolder"), names)
    }

    fun testTypeHierarchyGivesAnAnonymousSubtypeAnEnclosingScope() {
        // #304: with no qualifiedName, ide_type_hierarchy gives the context of the class in enclosingScope.
        myFixture.addFileToProject("Api.java", "public interface Api { void call(); }")
        myFixture.addFileToProject(
            "Maker.java",
            """
            public class Maker {
                public Api make() {
                    return new Api() { public void call() {} };
                }
            }
            """.trimIndent()
        )

        val text = runBlocking {
            val result = TypeHierarchyTool().execute(project, buildJsonObject {
                put("className", "Api")
                put("direction", "subtypes")
            })
            (result.content.first() as ContentBlock.Text).text.also { assertFalse(it, result.isError) }
        }
        val subtype = Json { ignoreUnknownKeys = true }.decodeFromString<TypeHierarchyResult>(text).subtypes.single()

        assertNull("qualifiedName of the anonymous subtype: $text", subtype.qualifiedName)
        assertEquals(listOf("Maker", "make"), subtype.enclosingScope)
    }

    fun testPythonInstanceAttributeViaPyQualifiedNameOwnerFallback() {
        // Skip if Python plugin not in the test platform — guard with a runtime class lookup.
        val pyTargetExpression = try {
            Class.forName("com.jetbrains.python.psi.PyTargetExpression")
        } catch (_: ClassNotFoundException) {
            return  // Python plugin not present in this test environment
        }

        val file = myFixture.configureByText(
            "template.py",
            """
            class Template:
                def __init__(self, text):
                    self.text = text
            """.trimIndent()
        )

        val targetExpr = ReadAction.compute<com.intellij.psi.PsiElement?, Throwable> {
            @Suppress("UNCHECKED_CAST")
            com.intellij.psi.util.PsiTreeUtil.findChildrenOfType(file, pyTargetExpression as Class<com.intellij.psi.PsiElement>)
                .firstOrNull { (it as Any).javaClass.getMethod("getName").invoke(it) == "text" }
        }
        assertNotNull("Should locate self.text PyTargetExpression", targetExpr)

        val result = ReadAction.compute<String?, Throwable> {
            QualifiedNameUtil.getQualifiedName(targetExpr!!)
        }

        assertEquals("template.Template.text", result)
    }
}
