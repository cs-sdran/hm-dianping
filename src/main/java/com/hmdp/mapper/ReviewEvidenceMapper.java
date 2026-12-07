package com.hmdp.mapper;

import com.hmdp.dto.ReviewEvidence;
import com.hmdp.dto.ReviewReference;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface ReviewEvidenceMapper {
    List<ReviewEvidence> findPage(@Param("shopId") Long shopId,
                                  @Param("afterType") ReviewEvidence.SourceType afterType,
                                  @Param("afterId") Long afterId,
                                  @Param("limit") int limit,
                                  @Param("includeText") boolean includeText);

    List<ReviewEvidence> verifyReferences(@Param("references") List<ReviewReference> references);
}
