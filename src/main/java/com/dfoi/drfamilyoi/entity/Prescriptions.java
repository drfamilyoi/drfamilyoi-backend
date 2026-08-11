package com.dfoi.drfamilyoi.entity;

public class Prescriptions {

  private String id;
  private String patientId;
  private String createdBy;
  private String imageUrl;
  private String diagnose;
  private String ocrStatus;
  private String ocrRawText;
  private String createdAt;

  public String getId() {
    return id;
  }

  public void setId(String id) {
    this.id = id;
  }

  public String getPatientId() {
    return patientId;
  }

  public void setPatientId(String patientId) {
    this.patientId = patientId;
  }

  public String getCreatedBy() {
    return createdBy;
  }

  public void setCreatedBy(String createdBy) {
    this.createdBy = createdBy;
  }

  public String getImageUrl() {
    return imageUrl;
  }

  public void setImageUrl(String imageUrl) {
    this.imageUrl = imageUrl;
  }

  public String getDiagnose() {
    return diagnose;
  }

  public void setDiagnose(String diagnose) {
    this.diagnose = diagnose;
  }

  public String getOcrStatus() {
    return ocrStatus;
  }

  public void setOcrStatus(String ocrStatus) {
    this.ocrStatus = ocrStatus;
  }

  public String getOcrRawText() {
    return ocrRawText;
  }

  public void setOcrRawText(String ocrRawText) {
    this.ocrRawText = ocrRawText;
  }

  public String getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(String createdAt) {
    this.createdAt = createdAt;
  }

}
