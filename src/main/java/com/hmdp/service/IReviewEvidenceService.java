package com.hmdp.service;

import com.hmdp.dto.Result;
import com.hmdp.dto.ReviewEvidence;
import com.hmdp.dto.ReviewReference;

import java.util.List;

public interface IReviewEvidenceService {
    Result findPage(Long shopId, ReviewEvidence.SourceType afterType, Long afterId, int limit, boolean includeText);

    Result verifyReferences(List<ReviewReference> references);
}
