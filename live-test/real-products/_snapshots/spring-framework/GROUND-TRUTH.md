# Captured ground truth: spring-framework

These results look wrong, but the IDE returns the same. Do not change the probe to "fix" them.
The window observations used IntelliJ IDEA 2026.3 (IU-263.7307.200).

- **spring-framework: the Kotlin extension functions `getBean` and `getBeansOfType` have the
  `qualifiedName` null.** Rows: `def-getBean-kotlin-ext-from-kotlin`,
  `explain-getBean-kotlin-ext-pos`, `find-symbol-BeanFactory.getBean-qualified` (3 items),
  `find-symbol-getBean-lang-kotlin` (3 items), `find-symbol-getBeansOfType` (1 item). These are
  top-level `inline fun <reified T : Any>` extensions in `BeanFactoryExtensions.kt` and
  `ListableBeanFactoryExtensions.kt`. Copy Reference on `getBean` at
  `BeanFactoryExtensions.kt:29` gives the path and the line
  (`org/springframework/beans/factory/BeanFactoryExtensions.kt:29`), and no qualified name.
- **spring-framework: `usage-getBean-kotlin-ext` counts 42 usages, Find Usages shows 39.** The
  tool gives one entry for each usage. The Find Usages view joins the usages of one line into
  one node, and the 42 usages are on 39 lines.
- **spring-framework: `find-symbol-getBean-lang-java` and `find-symbol-getBeansOfType` give no
  override.** Go to Symbol with `getBean` lists the 19 Java methods of the row. The observed
  part of the list (the first 30 items) has no `getBean` of `AbstractBeanFactory`,
  `StaticListableBeanFactory`, `DefaultListableBeanFactory` or `SimpleJndiBeanFactory`, which
  override `BeanFactory.getBean`. The Java contributor of Go to
  Symbol drops a Java method that has a super method (`DefaultSymbolNavigationContributor` calls
  `DefaultMethodNavigationContributor.hasSuperMethod`,
  `plugins/java/lib/modules/intellij.java.impl.jar`, build IU-263.7307.200). With the query
  `BeanFactory.getBean`, Go to Symbol lists these overrides too: its first 25 items are the 25
  of `find-symbol-BeanFactory.getBean-qualified`, and the next items have longer names. Go to
  Symbol with `getBeansOfType` was not observed.
- **spring-framework: `impls-ConfigurableApplicationContext.refresh` names the `refresh` of an
  anonymous class `org.springframework.context.support.ClassPathXmlApplicationContext#refresh`.**
  The method is in an anonymous subclass of `ClassPathXmlApplicationContext` in
  `ContextLoaderTests.java`, line 327. For a member of an anonymous class,
  `JavaQualifiedNameProvider.getMethodOrFieldQualifiedName` uses the base class type of the
  anonymous class (`plugins/java/lib/modules/intellij.java.impl.jar`, build IU-263.7307.200).
  Copy Reference on that method gives the same text. Go to Implementation on
  `ConfigurableApplicationContext.refresh` shows "4 found", as the row.
- **spring-framework: `hier-callee-AbstractApplicationContext.refresh-d1` lists 3 methods named
  `refresh` as callees.** The body of `refresh()` calls 24 methods. The 3 other entries are the
  methods that override `refresh()`, the same 3 as in
  `impls-ConfigurableApplicationContext.refresh`. The Callees view of the IDE adds them too:
  `CalleeMethodsTreeStructure.buildChildren` adds the result of
  `OverridingMethodsSearch.search(method, scope, true)` to the callees (bytecode offsets
  269-297, `plugins/java/lib/modules/intellij.java.impl.jar`, build IU-263.7307.200).
- **spring-framework: `usage-BeanPostProcessor-page1` and `-page2` count 157 usages, Find
  Usages also shows 4 non-code usages.** Find Usages shows "Usages in Project Files 157
  results" and a separate group "Non-code usages in Project Files 4 results". The tool searches
  no text occurrences (see the passes of `ide_find_usages` in `docs/ARCHITECTURE.md`).
- **spring-framework: `file-structure-AbstractApplicationContext.java` equals the Structure
  window.** The Structure tool window of IntelliJ IDEA 2026.3 in its default state (in the view
  options, only "Fields" and "Non-public" have a check mark) shows the class and 129 members.
  The tool gives the same 130 nodes with the same names, order and nesting: 132 lines with the
  file name and an empty line. The window hides the lambda of
  `finishBeanFactoryInitialization`, and so does the tool since #341; `show` with `lambdas`
  adds that node. One row differs by white space: a text export of the window has two spaces
  between `static class initializer` and the start of the comment after it, and the tool
  writes one (the rules for the white space of a name and of a signature are in
  `docs/USAGE.md`, `ide_file_structure`).
- **spring-framework: `impls-BeanPostProcessor` has 14 implementations with no name of their
  own.** The tool gives 76 implementations: the 76 entries of Go to Implementation ("Choose
  Implementation of BeanPostProcessor (76 found)", IntelliJ IDEA IU-263.7307.200). 14 of them
  have no name of their own: 13 Java anonymous classes in the test sources and one Kotlin object
  expression
  (`spring-context/src/test/kotlin/org/springframework/context/annotation/ConfigurationClassKotlinTests.kt`,
  line 87). Each has a name of the form `Anonymous in <method>() in <Class>`, the kind `CLASS`
  and no `qualifiedName`. Each name is equal to the text of its list entry on each character.
  Three entries have the same text
  (`Anonymous in nullReturningBeanPostProcessor() in AnnotationConfigApplicationContextTests`,
  lines 190, 207 and 218). For a nested class the tool gives only the name of the class, and
  the list shows "Name in Outer".
- **spring-framework: `impls-HandlerMapping-webmvc` has an anonymous class and a lambda.** The
  tool gives 21 implementations: the 21 entries of Go to Implementation ("Choose Implementation
  of HandlerMapping (21 found)", IntelliJ IDEA IU-263.7307.200). Two of them have no name of
  their own, and each has the text of its list entry as its name, with no `qualifiedName`.
  `Anonymous in mapping in AbstractUrlHandlerMappingTests` (kind `CLASS`) is the anonymous
  subclass of `AbstractUrlHandlerMapping` in the field `mapping`. The row of the kind `LAMBDA`
  (`spring-webmvc/src/test/java/org/springframework/web/servlet/handler/HandlerMappingIntrospectorTests.java`,
  line 178) has the name
  `request -> {...} in getMatchableWhereHandlerMappingDoesNotImplementMatchableInterface() in HandlerMappingIntrospectorTests`.
  The list shows `{...}` for the body of a lambda, also when the body is an expression: the
  source is `request -> new HandlerExecutionChain(new Object())`. For a nested class the tool
  gives only the name of the class, and the list shows "Name in Outer" (7 of the 21 entries).
- **spring-framework: the `-d20` type hierarchies have classes with no qualified name (#304).**
  `hier-sub-BeanPostProcessor-d20` gives 83 subtypes, `hier-sub-ApplicationContext-d20` 38 and
  `hier-sub-AbstractApplicationContext-d20` 28. 14, 9 and 9 of them are in test sources and
  have no qualified name of their own: Java anonymous classes, one Kotlin object expression and
  the local class `TestContext`. Each of them has `qualifiedName` null and an `enclosingScope`
  with the names around it, for example `["GenericApplicationContextTests",
  "refreshForAotRegisterProxyHint"]` for the anonymous class at
  `GenericApplicationContextTests.java`, line 615. The name of a node is the first part of the
  text of its node in the Type Hierarchy window (`ClassLikePsi.descriptorDisplayName`):
  `Anonymous class` for an anonymous class or an object expression. The rows with the suffix
  `-production-scope` give the same trees with the scope `production`, with none of these
  classes.
- **spring-framework: the data-flow rows.** Each `flow-` row was compared with the Dataflow
  window of IntelliJ IDEA 2026.3 (IU-263.7307.200) on 2026-12-19: the window showed the same rows
  with the same nesting and the same order.
  `flow-to-AntPathMatcher.setPathSeparator-pathSeparator-filter-slash` has the Java value filter
  `"/"` (the field "Filter value:" of the dialog) and 1 row with `duplicate: true`. The same
  anchor with no filter is no row. In the fleet IDE its result has 25 rows, and one of them is
  in a Spring XML file. A start of IntelliJ IDEA with a window ran without the plugin "JetBrains
  Ultimate", so it had no Spring support: its window and its tool result had the 24 other rows.
  So no window showed the XML row.
