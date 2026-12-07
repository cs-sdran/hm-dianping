package com.hmdp.controller;

import com.hmdp.dto.Result;
import com.hmdp.dto.ReviewEvidence;
import com.hmdp.dto.ReviewReference;
import com.hmdp.service.IReviewEvidenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/internal/assistant/reviews")
@RequiredArgsConstructor
public class AssistantReviewController {
    private final IReviewEvidenceService service;

    @GetMapping
    public Result list(@RequestParam(required = false) Long shopId,
                       @RequestParam(required = false) ReviewEvidence.SourceType afterType,
                       @RequestParam(required = false) Long afterId,
                       @RequestParam(defaultValue = "100") int limit) {
        return service.findPage(shopId, afterType, afterId, limit, true);
    }

    @GetMapping("/manifest")
    public Result manifest(@RequestParam(required = false) Long shopId,
                           @RequestParam(required = false) ReviewEvidence.SourceType afterType,
                           @RequestParam(required = false) Long afterId,
                           @RequestParam(defaultValue = "100") int limit) {
        return service.findPage(shopId, afterType, afterId, limit, false);
    }

    @PostMapping("/verify")
    public Result verify(@RequestBody List<ReviewReference> references) {
        return service.verifyReferences(references);
    }
}
