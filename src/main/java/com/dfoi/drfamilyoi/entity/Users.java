package com.dfoi.drfamilyoi.entity;

public class Users {

  private String id;
  private String email;
  private String fullName;
  private String role;
  private String fcmToken;
  private String avatarUrl;
  private String createdAt;
  private String updatedAt;
  private String phone;
  private String address;
  private String deletedAt;
  private String ratingAvg;
  private String ratingCount;

  public String getId() {
    return id;
  }

  public void setId(String id) {
    this.id = id;
  }

  public String getEmail() {
    return email;
  }

  public void setEmail(String email) {
    this.email = email;
  }

  public String getFullName() {
    return fullName;
  }

  public void setFullName(String fullName) {
    this.fullName = fullName;
  }

  public String getRole() {
    return role;
  }

  public void setRole(String role) {
    this.role = role;
  }

  public String getFcmToken() {
    return fcmToken;
  }

  public void setFcmToken(String fcmToken) {
    this.fcmToken = fcmToken;
  }

  public String getAvatarUrl() {
    return avatarUrl;
  }

  public void setAvatarUrl(String avatarUrl) {
    this.avatarUrl = avatarUrl;
  }

  public String getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(String createdAt) {
    this.createdAt = createdAt;
  }

  public String getUpdatedAt() {
    return updatedAt;
  }

  public void setUpdatedAt(String updatedAt) {
    this.updatedAt = updatedAt;
  }

  public String getPhone() {
    return phone;
  }

  public void setPhone(String phone) {
    this.phone = phone;
  }

  public String getAddress() {
    return address;
  }

  public void setAddress(String address) {
    this.address = address;
  }

  public String getDeletedAt() {
    return deletedAt;
  }

  public void setDeletedAt(String deletedAt) {
    this.deletedAt = deletedAt;
  }

  public String getRatingAvg() {
    return ratingAvg;
  }

  public void setRatingAvg(String ratingAvg) {
    this.ratingAvg = ratingAvg;
  }

  public String getRatingCount() {
    return ratingCount;
  }

  public void setRatingCount(String ratingCount) {
    this.ratingCount = ratingCount;
  }

}
