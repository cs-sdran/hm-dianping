package com.hmdp.service;

import com.hmdp.dto.QuoteRequest;
import com.hmdp.dto.Result;

import java.util.List;

public interface IQuoteService {

    Result createQuote(QuoteRequest request, Long userId);

    Result compareQuotes(List<QuoteRequest> requests, Long userId);

    Result verifyQuote(String quoteId, Long userId);

    Result requoteAfterClaim(Long batchId, Long userId);
}
