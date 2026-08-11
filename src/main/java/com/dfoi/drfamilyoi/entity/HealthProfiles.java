package com.dfoi.drfamilyoi.entity;

public class HealthProfiles {

  private String id;
  private String userId;
  private String dateOfBirth;
  private String gender;
  private String bloodType;
  private String weightKg;
  private String heightCm;
  private String medicalData;
  private String createdAt;

  public String getId() {
    return id;
  }

  public void setId(String id) {
    this.id = id;
  }

  public String getUserId() {
    return userId;
  }

  public void setUserId(String userId) {
    this.userId = userId;
  }

  public String getDateOfBirth() {
    return dateOfBirth;
  }

  public void setDateOfBirth(String dateOfBirth) {
    this.dateOfBirth = dateOfBirth;
  }

  public String getGender() {
    return gender;
  }

  public void setGender(String gender) {
    this.gender = gender;
  }

  public String getBloodType() {
    return bloodType;
  }

  public void setBloodType(String bloodType) {
    this.bloodType = bloodType;
  }

  public String getWeightKg() {
    return weightKg;
  }

  public void setWeightKg(String weightKg) {
    this.weightKg = weightKg;
  }

  public String getHeightCm() {
    return heightCm;
  }

  public void setHeightCm(String heightCm) {
    this.heightCm = heightCm;
  }

  public String getMedicalData() {
    return medicalData;
  }

  public void setMedicalData(String medicalData) {
    this.medicalData = medicalData;
  }

  public String getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(String createdAt) {
    this.createdAt = createdAt;
  }

}
