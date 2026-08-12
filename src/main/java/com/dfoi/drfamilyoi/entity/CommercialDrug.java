package com.dfoi.drfamilyoi.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;

import java.time.OffsetDateTime;
import java.util.UUID;

@Getter
@Setter
@Entity
@Table(name = "commercial_drugs")
public class CommercialDrug {
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    @Column(name = "id", nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "monograph_id")
    private ClinicalMonograph monograph;

    @Column(name = "ten_thuoc", nullable = false, length = Integer.MAX_VALUE)
    private String tenThuoc;

    @Column(name = "hoat_chat_chinh", length = Integer.MAX_VALUE)
    private String hoatChatChinh;

    @Column(name = "dang_bao_che", length = Integer.MAX_VALUE)
    private String dangBaoChe;

    @Column(name = "duong_dung", length = Integer.MAX_VALUE)
    private String duongDung;

    @Column(name = "dong_goi", length = Integer.MAX_VALUE)
    private String dongGoi;

    @Column(name = "ham_luong", length = Integer.MAX_VALUE)
    private String hamLuong;

    @Column(name = "tieu_chuan", length = Integer.MAX_VALUE)
    private String tieuChuan;

    @Column(name = "tuoi_tho", length = Integer.MAX_VALUE)
    private String tuoiTho;

    @Column(name = "ghi_chu", length = Integer.MAX_VALUE)
    private String ghiChu;

    @Column(name = "so_dang_ky", length = Integer.MAX_VALUE)
    private String soDangKy;

    @Column(name = "so_dang_ky_cu", length = Integer.MAX_VALUE)
    private String soDangKyCu;

    @Column(name = "so_quyet_dinh", length = Integer.MAX_VALUE)
    private String soQuyetDinh;

    @Column(name = "ngay_cap_so_dang_ky")
    private OffsetDateTime ngayCapSoDangKy;

    @Column(name = "cong_ty_dang_ky", length = Integer.MAX_VALUE)
    private String congTyDangKy;

    @Column(name = "nuoc_dang_ky", length = Integer.MAX_VALUE)
    private String nuocDangKy;

    @Column(name = "cong_ty_san_xuat", length = Integer.MAX_VALUE)
    private String congTySanXuat;

    @Column(name = "nuoc_san_xuat", length = Integer.MAX_VALUE)
    private String nuocSanXuat;

    @Column(name = "phan_loai_thuoc_enum")
    private Integer phanLoaiThuocEnum;

    @ColumnDefault("true")
    @Column(name = "is_active")
    private Boolean isActive;

    @ColumnDefault("false")
    @Column(name = "is_da_rut_so_dang_ky")
    private Boolean isDaRutSoDangKy;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at")
    private OffsetDateTime createdAt;

    @Column(name = "dia_chi_dang_ky", length = Integer.MAX_VALUE)
    private String diaChiDangKy;

    @Column(name = "dia_chi_san_xuat", length = Integer.MAX_VALUE)
    private String diaChiSanXuat;

    @Column(name = "dot_cap", length = Integer.MAX_VALUE)
    private String dotCap;

    @ColumnDefault("false")
    @Column(name = "is_duoc_phep")
    private Boolean isDuocPhep;

    @ColumnDefault("false")
    @Column(name = "is_het_han")
    private Boolean isHetHan;

    @Column(name = "ma_so_ho_so_gia_han", length = Integer.MAX_VALUE)
    private String maSoHoSoGiaHan;

    @Column(name = "ngay_gia_han_so_dang_ky")
    private OffsetDateTime ngayGiaHanSoDangKy;

    @Column(name = "ngay_het_han_so_dang_ky")
    private OffsetDateTime ngayHetHanSoDangKy;

    @Column(name = "ngay_tiep_nhan_hs_gia_han")
    private OffsetDateTime ngayTiepNhanHsGiaHan;


}