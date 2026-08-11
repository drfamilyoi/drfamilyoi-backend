package com.dfoi.drfamilyoi.entity;

public class FamilyRelationships {

  private String id;
  private String caregiverId;
  private String patientId;
  private String relationship;
  private String canEdit;
  private String createdAt;

  public String getId() {
    return id;
  }

  public void setId(String id) {
    this.id = id;
  }

  public String getCaregiverId() {
    return caregiverId;
  }

  public void setCaregiverId(String caregiverId) {
    this.caregiverId = caregiverId;
  }

  public String getPatientId() {
    return patientId;
  }

  public void setPatientId(String patientId) {
    this.patientId = patientId;
  }

  public String getRelationship() {
    return relationship;
  }

  public void setRelationship(String relationship) {
    this.relationship = relationship;
  }

  public String getCanEdit() {
    return canEdit;
  }

  public void setCanEdit(String canEdit) {
    this.canEdit = canEdit;
  }

  public String getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(String createdAt) {
    this.createdAt = createdAt;
  }

}
