package org.batfish.representation.compiled_policy;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.Assert.assertThrows;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import org.batfish.common.util.Resources;
import org.batfish.datamodel.Configuration;
import org.batfish.datamodel.DeviceModel;
import org.batfish.datamodel.ExprAclLine;
import org.batfish.datamodel.FilterResult;
import org.batfish.datamodel.Flow;
import org.batfish.datamodel.Ip;
import org.batfish.datamodel.IpProtocol;
import org.batfish.datamodel.LineAction;
import org.batfish.datamodel.acl.AclTracer;
import org.batfish.datamodel.flow.Trace;
import org.batfish.datamodel.trace.TraceTree;
import org.batfish.main.Batfish;
import org.batfish.main.BatfishTestUtils;
import org.batfish.main.TestrigText;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class CompiledPolicyConfigurationTest {
  @Rule public TemporaryFolder _folder = new TemporaryFolder();

  private static final String VALID =
      "{\"schemaVersion\":\"1.0\",\"snapshotId\":\"test\","
          + "\"compiler\":{\"name\":\"test\",\"version\":\"1\"},"
          + "\"compatibility\":{\"supportedFeatures\":[],\"partiallySupportedFeatures\":[],\"unsupportedFeatures\":[],\"warnings\":[]},"
          + "\"nodes\":[{\"id\":\"policy-1\",\"hostname\":\"policy\","
          + "\"sourcePlatform\":\"NUTANIX_FLOW\",\"syntheticRole\":\"DISTRIBUTED_FIREWALL\","
          + "\"vrfs\":[{\"name\":\"default\"}],"
          + "\"ipSpaces\":[{\"name\":\"web\",\"value\":{\"type\":\"ip\",\"value\":\"10.10.10.10\"}},"
          + "{\"name\":\"db\",\"value\":{\"type\":\"ip\",\"value\":\"10.20.20.20\"}}],"
          + "\"acls\":[{\"name\":\"policy\",\"lines\":["
          + line(
              "forward",
              10,
              "PRIMARY_FORWARD",
              "web",
              "db",
              "PERMIT",
              ",\"ipProtocol\":\"TCP\",\"destinationPorts\":[1433]")
          + ","
          + line(
              "return",
              20,
              "STATEFUL_RETURN_APPROXIMATION",
              "db",
              "web",
              "PERMIT",
              ",\"ipProtocol\":\"TCP\",\"sourcePorts\":[1433]")
          + ","
          + line("default-deny", 30, "DEFAULT_DENY", "web", "db", "DENY", "")
          + "]}],\"interfaces\":[{\"name\":\"web-side\",\"vrf\":\"default\",\"address\":\"10.10.10.1/24\",\"incomingFilter\":\"policy\"}]}]}";
  private static final String EXAMPLE_RESOURCE =
      "org/batfish/representation/compiled_policy/compiled-policy.json";

  private static String line(
      String id,
      int lineOrder,
      String role,
      String source,
      String destination,
      String action,
      String fields) {
    return String.format(
        "{\"id\":\"%s\",\"lineOrder\":%s,\"action\":\"%s\",\"sourceIpSpace\":{\"type\":\"reference\",\"name\":\"%s\"},"
            + "\"destinationIpSpace\":{\"type\":\"reference\",\"name\":\"%s\"},\"compilationRole\":\"%s\",\"primarySourceRule\":{\"id\":\"rule-uuid\",\"name\":\"Web"
            + " to Database\"},\"description\":\"Web to Database compiled rule\"%s}",
        id, lineOrder, action, source, destination, role, fields);
  }

  @Test
  public void testConversionAndProvenance() throws Exception {
    List<Configuration> configs =
        CompiledPolicyConfiguration.fromJson("configs/compiled-policy.json", VALID)
            .toVendorIndependentConfigurations();
    assertThat(configs, hasSize(1));
    Configuration config = configs.get(0);
    assertThat(config.getDeviceModel(), equalTo(DeviceModel.NUTANIX_FLOW_DISTRIBUTED_FIREWALL));
    ExprAclLine reverse = (ExprAclLine) config.getIpAccessLists().get("policy").getLines().get(1);
    assertThat(reverse.getName(), equalTo("return"));
    assertThat(
        reverse.getTraceElement().getText(), containsString("STATEFUL_RETURN_APPROXIMATION"));
    assertThat(reverse.getVendorStructureId().get().getStructureName(), equalTo("rule-uuid"));
  }

  @Test
  public void testSourcePlatformAndRoleMappings() throws Exception {
    assertThat(
        convertSingle(
                VALID
                    .replace("NUTANIX_FLOW", "CISCO_ACI")
                    .replace("DISTRIBUTED_FIREWALL", "ACI_CONTRACT_BOUNDARY"))
            .getDeviceModel(),
        equalTo(DeviceModel.CISCO_ACI_CONTRACT_BOUNDARY));
    assertThat(
        convertSingle(VALID.replace("NUTANIX_FLOW", "VMWARE_NSX_T")).getDeviceModel(),
        equalTo(DeviceModel.VMWARE_NSX_T_DISTRIBUTED_FIREWALL));
    assertThat(
        convertSingle(
                VALID
                    .replace("NUTANIX_FLOW", "GENERIC")
                    .replace("DISTRIBUTED_FIREWALL", "GENERIC_POLICY_BOUNDARY"))
            .getDeviceModel(),
        equalTo(DeviceModel.GENERIC_COMPILED_POLICY));
  }

  private static Configuration convertSingle(String document) throws Exception {
    return CompiledPolicyConfiguration.fromJson("compiled-policy.json", document)
        .toVendorIndependentConfigurations()
        .get(0);
  }

  @Test
  public void testNormalSnapshotDiscoveryAndLoading() throws Exception {
    Batfish batfish =
        BatfishTestUtils.getBatfishFromTestrigText(
            TestrigText.builder()
                .setConfigurationBytes(
                    ImmutableMap.of(
                        "compiled-policy.json", Resources.readResourceBytes(EXAMPLE_RESOURCE)))
                .build(),
            _folder);
    Map<String, Configuration> configs = batfish.loadConfigurations(batfish.getSnapshot());
    assertThat(configs.keySet(), equalTo(java.util.Set.of("web", "policy-boundary", "database")));
  }

  @Test
  public void testEndToEndReachability() throws Exception {
    Batfish batfish =
        BatfishTestUtils.getBatfishFromTestrigText(
            TestrigText.builder()
                .setConfigurationBytes(
                    ImmutableMap.of(
                        "compiled-policy.json", Resources.readResourceBytes(EXAMPLE_RESOURCE)))
                .build(),
            _folder);
    batfish.computeDataPlane(batfish.getSnapshot());
    Flow sql = flow("web", Ip.parse("10.10.10.10"), Ip.parse("10.20.20.20"), 49152, 1433);
    Flow ssh = flow("web", Ip.parse("10.10.10.10"), Ip.parse("10.20.20.20"), 49152, 22);
    Flow unrelated = flow("web", Ip.parse("10.10.10.99"), Ip.parse("10.20.20.20"), 49152, 1433);
    Flow reverse = flow("database", Ip.parse("10.20.20.20"), Ip.parse("10.10.10.10"), 1433, 49152);
    SortedMap<Flow, List<Trace>> traces =
        batfish
            .getTracerouteEngine(batfish.getSnapshot())
            .computeTraces(ImmutableSet.of(sql, ssh, unrelated, reverse), false);
    assertThat(traces.get(sql).get(0).getDisposition().isSuccessful(), equalTo(true));
    assertThat(traces.get(ssh).get(0).getDisposition().isSuccessful(), equalTo(false));
    assertThat(traces.get(unrelated).get(0).getDisposition().isSuccessful(), equalTo(false));
    assertThat(traces.get(reverse).get(0).getDisposition().isSuccessful(), equalTo(true));
  }

  @Test
  public void testAclBehavior() throws Exception {
    Configuration config =
        CompiledPolicyConfiguration.fromJson("compiled-policy.json", VALID)
            .toVendorIndependentConfigurations()
            .get(0);
    Flow sql = flow(Ip.parse("10.10.10.10"), Ip.parse("10.20.20.20"), 1433);
    Flow ssh = flow(Ip.parse("10.10.10.10"), Ip.parse("10.20.20.20"), 22);
    assertThat(
        config
            .getIpAccessLists()
            .get("policy")
            .filter(sql, null, config.getIpAccessLists(), config.getIpSpaces())
            .getAction(),
        equalTo(LineAction.PERMIT));
    assertThat(
        config
            .getIpAccessLists()
            .get("policy")
            .filter(ssh, null, config.getIpAccessLists(), config.getIpSpaces())
            .getAction(),
        equalTo(LineAction.DENY));
  }

  @Test
  public void testMatchedReverseTraceReferencesOriginalRule() throws Exception {
    Configuration config =
        CompiledPolicyConfiguration.fromJson("compiled-policy.json", VALID)
            .toVendorIndependentConfigurations()
            .get(0);
    Flow reverse = flow("database", Ip.parse("10.20.20.20"), Ip.parse("10.10.10.10"), 1433, 49152);
    List<TraceTree> trace =
        AclTracer.trace(
            config.getIpAccessLists().get("policy"),
            reverse,
            null,
            config.getIpAccessLists(),
            config.getIpSpaces(),
            ImmutableMap.of());
    assertThat(trace, hasSize(1));
    assertThat(
        trace.get(0).getTraceElement().getText(), containsString("STATEFUL_RETURN_APPROXIMATION"));
    assertThat(
        trace.get(0).getTraceElement().getFragments().stream()
            .filter(fragment -> fragment instanceof org.batfish.datamodel.TraceElement.LinkFragment)
            .map(fragment -> (org.batfish.datamodel.TraceElement.LinkFragment) fragment)
            .findFirst()
            .get()
            .getVendorStructureId()
            .getStructureName(),
        equalTo("rule-uuid"));
  }

  @Test
  public void testSourceObjectAlsoBecomesNativeTraceLink() throws Exception {
    String withSourceObject =
        VALID.replace(
            "\"primarySourceRule\":{\"id\":\"rule-uuid\",\"name\":\"Web to Database\"}",
            "\"primarySourceRule\":{\"id\":\"rule-uuid\",\"name\":\"Web to Database\"},"
                + "\"sourceObjects\":[{\"id\":\"group-uuid\",\"name\":\"Web tier\"}]");
    Configuration config = convertSingle(withSourceObject);
    ExprAclLine reverse = (ExprAclLine) config.getIpAccessLists().get("policy").getLines().get(1);
    assertThat(reverse.getTraceElement().getText(), containsString("source object Web tier"));
    assertThat(
        reverse.getTraceElement().getFragments().stream()
            .filter(fragment -> fragment instanceof org.batfish.datamodel.TraceElement.LinkFragment)
            .map(fragment -> (org.batfish.datamodel.TraceElement.LinkFragment) fragment)
            .anyMatch(link -> link.getVendorStructureId().getStructureName().equals("group-uuid")),
        equalTo(true));
  }

  @Test
  public void testDefaultDenyVisibleInTrace() throws Exception {
    Configuration config =
        CompiledPolicyConfiguration.fromJson("compiled-policy.json", VALID)
            .toVendorIndependentConfigurations()
            .get(0);
    List<TraceTree> trace =
        AclTracer.trace(
            config.getIpAccessLists().get("policy"),
            flow(Ip.parse("10.10.10.10"), Ip.parse("10.20.20.20"), 22),
            null,
            config.getIpAccessLists(),
            config.getIpSpaces(),
            ImmutableMap.of());
    assertThat(trace, hasSize(1));
    assertThat(trace.get(0).getTraceElement().getText(), containsString("DEFAULT_DENY"));
  }

  private static Flow flow(Ip source, Ip destination, int port) {
    return flow("web", source, destination, 49152, port);
  }

  private static Flow flow(
      String ingressNode, Ip source, Ip destination, int sourcePort, int destinationPort) {
    return Flow.builder()
        .setIngressNode(ingressNode)
        .setIngressVrf(Configuration.DEFAULT_VRF_NAME)
        .setSrcIp(source)
        .setDstIp(destination)
        .setIpProtocol(IpProtocol.TCP)
        .setSrcPort(sourcePort)
        .setDstPort(destinationPort)
        .build();
  }

  @Test
  public void testUnknownSchemaFails() {
    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class,
            () -> CompiledPolicyConfiguration.validateJson(VALID.replace("1.0", "2.0")));
    assertThat(e.getMessage(), containsString("Unsupported compiled-policy schema version"));
  }

  @Test
  public void testDuplicateNodeFails() {
    int endOfNodes = VALID.lastIndexOf("]}");
    String duplicate =
        VALID.substring(0, endOfNodes) + ",{\"id\":\"policy-1\"}" + VALID.substring(endOfNodes);
    assertThrows(
        IllegalArgumentException.class, () -> CompiledPolicyConfiguration.validateJson(duplicate));
  }

  @Test
  public void testUnresolvedIpSpaceFails() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompiledPolicyConfiguration.validateJson(
                VALID.replace("\"name\":\"web\"}", "\"name\":\"missing\"}")));
  }

  @Test
  public void testDuplicateAclLineIdFails() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompiledPolicyConfiguration.validateJson(
                VALID.replace("\"id\":\"return\"", "\"id\":\"forward\"")));
  }

  @Test
  public void testUnresolvedGeneratedRuleReferenceFails() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompiledPolicyConfiguration.validateJson(
                VALID.replace(
                    "\"compilationRole\":\"STATEFUL_RETURN_APPROXIMATION\",",
                    "\"compilationRole\":\"STATEFUL_RETURN_APPROXIMATION\",\"derivedFromGeneratedRuleIds\":[\"missing\"],")));
  }

  @Test
  public void testUnsupportedIpSpaceOperationFails() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompiledPolicyConfiguration.validateJson(
                VALID.replace("\"type\":\"ip\"", "\"type\":\"intersection\"")));
  }

  @Test
  public void testReportedUnsupportedFeatureFails() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompiledPolicyConfiguration.validateJson(
                VALID.replace(
                    "\"unsupportedFeatures\":[]",
                    "\"unsupportedFeatures\":[\"stateful-inspection\"]")));
  }

  @Test
  public void testPrefixAndUnionIpSpaces() throws Exception {
    String withUnion =
        VALID.replace(
            "{\"type\":\"ip\",\"value\":\"10.10.10.10\"}",
            "{\"type\":\"union\",\"members\":[{\"type\":\"ip\",\"value\":\"10.10.10.10\"},{\"type\":\"prefix\",\"value\":\"10.10.11.0/24\"}]}");
    Configuration config = convertSingle(withUnion);
    assertThat(config.getIpSpaces().keySet(), equalTo(java.util.Set.of("web", "db")));
  }

  @Test
  public void testCyclicIpSpaceReferencesFail() {
    String cyclic =
        VALID
            .replace(
                "{\"type\":\"ip\",\"value\":\"10.10.10.10\"}",
                "{\"type\":\"reference\",\"name\":\"db\"}")
            .replace(
                "{\"type\":\"ip\",\"value\":\"10.20.20.20\"}",
                "{\"type\":\"reference\",\"name\":\"web\"}");
    assertThrows(
        IllegalArgumentException.class, () -> CompiledPolicyConfiguration.validateJson(cyclic));
  }

  @Test
  public void testMultipleInterfaceAddresses() throws Exception {
    Configuration config =
        convertSingle(
            VALID.replace(
                "\"address\":\"10.10.10.1/24\"",
                "\"addresses\":[\"10.10.10.1/24\",\"10.10.11.1/24\"]"));
    assertThat(config.getAllInterfaces().get("web-side").getAllAddresses(), hasSize(2));
  }

  @Test
  public void testDeterministicLineOrder() throws Exception {
    Configuration first =
        CompiledPolicyConfiguration.fromJson("compiled-policy.json", VALID)
            .toVendorIndependentConfigurations()
            .get(0);
    Configuration second =
        CompiledPolicyConfiguration.fromJson("compiled-policy.json", VALID)
            .toVendorIndependentConfigurations()
            .get(0);
    assertThat(
        first.getIpAccessLists().get("policy").getLines(),
        equalTo(second.getIpAccessLists().get("policy").getLines()));
    assertThat(first.getHostname(), equalTo(second.getHostname()));
    assertThat(first.getIpAccessLists().keySet(), equalTo(second.getIpAccessLists().keySet()));
    Flow sql = flow(Ip.parse("10.10.10.10"), Ip.parse("10.20.20.20"), 1433);
    FilterResult firstResult =
        first
            .getIpAccessLists()
            .get("policy")
            .filter(sql, null, first.getIpAccessLists(), first.getIpSpaces());
    FilterResult secondResult =
        second
            .getIpAccessLists()
            .get("policy")
            .filter(sql, null, second.getIpAccessLists(), second.getIpSpaces());
    assertThat(firstResult.getAction(), equalTo(secondResult.getAction()));
    assertThat(firstResult.getMatchLine(), equalTo(secondResult.getMatchLine()));
  }

  @Test
  public void testMissingInterfaceAclFails() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CompiledPolicyConfiguration.validateJson(
                VALID.replace("\"incomingFilter\":\"policy\"", "\"incomingFilter\":\"missing\"")));
  }
}
