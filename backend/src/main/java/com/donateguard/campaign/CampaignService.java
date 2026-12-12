package com.donateguard.campaign;

import com.donateguard.campaign.CampaignDto.VerifiedCampaignDetail;
import com.donateguard.campaign.CampaignDto.VerifiedCampaignSummary;
import com.donateguard.common.exception.AppException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CampaignService {

    private final VerifiedCampaignRepository repository;

    @Transactional(readOnly = true)
    public List<VerifiedCampaignSummary> list(String query) {
        List<VerifiedCampaign> rows = (query == null || query.isBlank())
                ? repository.findAllByOrderByVerifiedAtDesc()
                : repository.search(query.trim());
        return rows.stream().map(VerifiedCampaignSummary::from).toList();
    }

    @Transactional(readOnly = true)
    public VerifiedCampaignDetail getById(Long id) {
        VerifiedCampaign campaign = repository.findById(id)
                .orElseThrow(() -> new AppException(
                        HttpStatus.NOT_FOUND,
                        "CAMPAIGN_NOT_FOUND",
                        "Không tìm thấy chiến dịch chính thống với mã này."));
        return VerifiedCampaignDetail.from(campaign);
    }
}
