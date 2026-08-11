package com.dfoi.drfamilyoi.entity;

public class MedicationPlans {

  private String id;
  private String patientId;
  private String prescriptionId;
  private String commercialDrugId;
  private String customMedicineName;
  private String dosage;
  private String instructions;
  private String frequencyType;
  private String stockQuantity;
  private String startDate;
  private String endDate;
  private String status;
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

  public String getPrescriptionId() {
    return prescriptionId;
  }

  public void setPrescriptionId(String prescriptionId) {
    this.prescriptionId = prescriptionId;
  }

  public String getCommercialDrugId() {
    return commercialDrugId;
  }

  public void setCommercialDrugId(String commercialDrugId) {
    this.commercialDrugId = commercialDrugId;
  }

  public String getCustomMedicineName() {
    return customMedicineName;
  }

  public void setCustomMedicineName(String customMedicineName) {
    this.customMedicineName = customMedicineName;
  }

  public String getDosage() {
    return dosage;
  }

  public void setDosage(String dosage) {
    this.dosage = dosage;
  }

  public String getInstructions() {
    return instructions;
  }

  public void setInstructions(String instructions) {
    this.instructions = instructions;
  }

  public String getFrequencyType() {
    return frequencyType;
  }

  public void setFrequencyType(String frequencyType) {
    this.frequencyType = frequencyType;
  }

  public String getStockQuantity() {
    return stockQuantity;
  }

  public void setStockQuantity(String stockQuantity) {
    this.stockQuantity = stockQuantity;
  }

  public String getStartDate() {
    return startDate;
  }

  public void setStartDate(String startDate) {
    this.startDate = startDate;
  }

  public String getEndDate() {
    return endDate;
  }

  public void setEndDate(String endDate) {
    this.endDate = endDate;
  }

  public String getStatus() {
    return status;
  }

  public void setStatus(String status) {
    this.status = status;
  }

  public String getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(String createdAt) {
    this.createdAt = createdAt;
  }

}
