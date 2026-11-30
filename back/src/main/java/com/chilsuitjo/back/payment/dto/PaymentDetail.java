package com.chilsuitjo.back.payment.dto;

import com.chilsuitjo.back.global.common.PartySide;
import com.chilsuitjo.back.payment.rule.ConfirmStrength;
import com.chilsuitjo.back.payment.rule.PayeeKind;
import com.chilsuitjo.back.payment.rule.PayerKind;
import com.chilsuitjo.back.payment.rule.PaymentResponse;
import com.chilsuitjo.back.photo.dto.PhotoCard;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** 수리 건 상세에서 보는 지불 한 줄. 응답할 때 {@code versionNo}를 본 판 번호로 보낸다. */
public record PaymentDetail(
    UUID id,
    int versionNo,
    PartySide recordedBy,
    Instant createdAt,
    PayerKind payerKind,
    String payerLabel,
    PayeeKind payeeKind,
    String payeeLabel,
    long amount,
    LocalDate paidOn,
    String evidenceKind,
    ConfirmStrength confirmStrength,
    PaymentResponse response,
    String responseReason,
    Instant respondedAt,
    List<PhotoCard> photos,
    List<String> availableActions) {}
