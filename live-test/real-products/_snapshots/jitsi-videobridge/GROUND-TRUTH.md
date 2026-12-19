# Captured ground truth: jitsi-videobridge

These results look wrong, but the IDE returns the same. Do not change the probe to "fix" them.
The window observations used IntelliJ IDEA 2026.3 (IU-263.7307.200).

- **jitsi-videobridge: `usage-PacketInfo-page1` counts 460 usages, Find Usages shows 457.**
  The tool gives one entry for each usage. The Find Usages view joins the usages of one line
  into one node: grouped by module only, it shows 424 results (303 in `jitsi-media-transform`,
  121 in `jitsi-videobridge`), and the 460 usages of the tool are on 424 lines, 303 and 121 per
  module. Grouped by usage type, it shows 457, because it joins only the usages of one line with
  the same usage type. The 16 comment usages are the KDoc links `[PacketInfo]`; a plain-text
  mention in a comment is no usage, in the tool and in the view.
- **jitsi-videobridge: `usage-Endpoint.wants-base-java` has 5 usages, Find Usages shows 4.**
  `Endpoint.wants` (Kotlin) overrides `PotentialPacketHandler.wants` (Java). The tool also
  searches the base method and marks such usages BASE (see "Where a tool differs from the IDE
  on purpose" in `docs/ARCHITECTURE.md`). The fifth usage is `relay.wants(...)` in
  `Conference.java`, a call through `Relay`, with the mark BASE.
- **jitsi-videobridge: `find-symbol-rewriteRtp` gives 11 of the 13 declarations.** Go to
  Symbol shows the same 11. The Java contributor of Go to Symbol drops a Java method that has a
  super method (`DefaultSymbolNavigationContributor` calls
  `DefaultMethodNavigationContributor.hasSuperMethod`, `plugins/java/lib/modules/intellij.java.impl.jar`,
  build IU-263.7307.200). So the two Java overrides are missing, and the Kotlin overrides stay.
  `find-symbol-rewriteRtp-lang-java` has 3 items and `-lang-kotlin` has 8.
- **jitsi-videobridge: in `hier-caller-AbstractEndpointMessageTransport.onMessage-d2`, the two
  Java nodes `EndpointMessageTransport.onDataChannelMessage` and `.webSocketTextReceived` have
  no children.** The Callers view shows no child under `onDataChannelMessage` either. These
  methods implement listener interfaces, and their callers call the interface method. As the
  root of a call hierarchy, each of them has one caller (`onIncomingMsg`, `onWebSocketText`).
  The Kotlin nodes `RelayMessageTransport.*` have one child each.
- **jitsi-videobridge: `hier-caller-ByteBufferPool.returnBuffer-production-scope` names a
  caller `org.ice4j.util.BufferHandler#handleBuffer`.** The caller is `handleBuffer` of an
  object expression in `IceTransport.kt`. The tool takes the qualified name from the
  `QualifiedNameProvider` of the IDE. For a member of an anonymous class,
  `JavaQualifiedNameProvider.getMethodOrFieldQualifiedName` uses the base class type of the
  anonymous class (`plugins/java/lib/modules/intellij.java.impl.jar`, build IU-263.7307.200).
  The name is the name of the library method that the object expression implements.
- **jitsi-videobridge: `super-DataChannelPacket.clone-kotlin` has two super methods.** The tool
  gives `Packet.clone` (Kotlin) and `Object.clone`: it gives all levels on purpose. Go to Super
  Method (Ctrl+U) goes to `Packet.clone` only, its direct super method.
- **jitsi-videobridge: `hier-callee-EndpointMessageTransport.webSocketTextReceived` was empty
  one time.** The first call after a project switch, during the Maven sync of the open, gave
  no callee. Each other run gave the 5 callees of the Callees view. The harness took the IDE as
  ready during the sync. See "The Maven project in IntelliJ" in
  `live-test/real-products/_setup/jitsi-videobridge/notes.md`.
- **jitsi-videobridge: `impls-RtcpListener` gives 3 Kotlin object expressions as Java
  anonymous classes.** The tool gives 10 implementations: the 10 entries of Go to
  Implementation of IntelliJ IDEA ("Choose Implementation of RtcpListener (10 found)"). 3 of
  them are Kotlin object expressions that implement the Java interface, in `Relay.kt` (line
  277), `RelayEndpointSender.kt` (line 63) and `RelayedEndpoint.kt` (line 80). The IDE shows
  such an object expression as a Java anonymous class. Their names are
  `Anonymous in getTransceiver() in Relay`,
  `Anonymous in getRtcpEventNotifier() in RelayEndpointSender` and
  `Anonymous in getRtcpEventNotifier() in RelayedEndpoint`, with the kind `CLASS` and no
  `qualifiedName`. These are the texts of the list entries; the list shows the package
  `(org.jitsi.videobridge.relay)` as the location.
- **jitsi-videobridge: the data-flow rows.** Each `flow-` row was compared with the Dataflow
  window of IntelliJ IDEA 2026.3 (IU-263.7307.200, the Kotlin plugin in K2 mode) on 2026-12-19:
  the window showed the same rows with the same nesting and the same order.
  - A Kotlin call of a Java method is a leaf row at the name of the called method, not at the
    argument of the call.
  - `flow-from-GoogleCcEstimator.GoogleCcEstimator-diagnosticContext` has 12 rows with the
    `remark` "Variable dereferenced". The window shows each of them in gray, with no remark
    text. The row with `-no-dereferences` is the same tree without these 12 rows: the checkbox
    "Show method calls and field accesses on variable being analyzed" of the dialog is off.
  - `flow-to-GoogleCcEstimator.getCurrentBw-latestEstimate` has 5 rows with `duplicate: true`.
    The window shows such a row with no children and no mark, and after Expand All it gives the
    children to the same copies as the tool.
- **jitsi-videobridge: parked rows.** Each of these rows shows an open defect (see "Parked
  rows" in `live-test/CONVENTIONS.md`).

  | Row | Issue | Defect |
  |---|---|---|
  | `find-file-RtpPacket.kt-production-scope` | #271 | The tool gives 6 files. Go to File with the scope "Project Production Files" also lists files that match through the directory path, for example `RtcpFbPliPacket.kt`, `PaddingVideoPacket.kt` and `ParsedVideoPacket.kt`. |
