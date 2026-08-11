package com.dfoi.drfamilyoi.entity;

public class Wallets {

  private String id;
  private String pharmacistId;
  private String balance;
  private String totalEarned;
  private String updatedAt;
  private String createdAt;
  private String version;

  public String getId() {
    return id;
  }

  public void setId(String id) {
    this.id = id;
  }

  public String getPharmacistId() {
    return pharmacistId;
  }

  public void setPharmacistId(String pharmacistId) {
    this.pharmacistId = pharmacistId;
  }

  public String getBalance() {
    return balance;
  }

  public void setBalance(String balance) {
    this.balance = balance;
  }

  public String getTotalEarned() {
    return totalEarned;
  }

  public void setTotalEarned(String totalEarned) {
    this.totalEarned = totalEarned;
  }

  public String getUpdatedAt() {
    return updatedAt;
  }

  public void setUpdatedAt(String updatedAt) {
    this.updatedAt = updatedAt;
  }

  public String getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(String createdAt) {
    this.createdAt = createdAt;
  }

  public String getVersion() {
    return version;
  }

  public void setVersion(String version) {
    this.version = version;
  }

}
