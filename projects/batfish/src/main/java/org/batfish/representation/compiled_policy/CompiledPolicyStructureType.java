package org.batfish.representation.compiled_policy;

import org.batfish.vendor.StructureType;

/** Structures defined by a compiled-policy document and linkable from Batfish traces. */
public enum CompiledPolicyStructureType implements StructureType {
  SOURCE_OBJECT("compiled-policy source object"),
  SOURCE_RULE("compiled-policy source rule");

  private final String _description;

  CompiledPolicyStructureType(String description) {
    _description = description;
  }

  @Override
  public String getDescription() {
    return _description;
  }
}
