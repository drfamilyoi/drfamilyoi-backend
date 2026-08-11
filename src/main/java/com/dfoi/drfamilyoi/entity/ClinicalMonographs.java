package com.dfoi.drfamilyoi.entity;

public class ClinicalMonographs {

  private String id;
  private String activeIngredientName;
  private String pharmacologicalClass;
  private String indications;
  private String contraindications;
  private String sideEffects;
  private String interactions;
  private String createdAt;

  public String getId() {
    return id;
  }

  public void setId(String id) {
    this.id = id;
  }

  public String getActiveIngredientName() {
    return activeIngredientName;
  }

  public void setActiveIngredientName(String activeIngredientName) {
    this.activeIngredientName = activeIngredientName;
  }

  public String getPharmacologicalClass() {
    return pharmacologicalClass;
  }

  public void setPharmacologicalClass(String pharmacologicalClass) {
    this.pharmacologicalClass = pharmacologicalClass;
  }

  public String getIndications() {
    return indications;
  }

  public void setIndications(String indications) {
    this.indications = indications;
  }

  public String getContraindications() {
    return contraindications;
  }

  public void setContraindications(String contraindications) {
    this.contraindications = contraindications;
  }

  public String getSideEffects() {
    return sideEffects;
  }

  public void setSideEffects(String sideEffects) {
    this.sideEffects = sideEffects;
  }

  public String getInteractions() {
    return interactions;
  }

  public void setInteractions(String interactions) {
    this.interactions = interactions;
  }

  public String getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(String createdAt) {
    this.createdAt = createdAt;
  }

}
