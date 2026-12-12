package com.donateguard.campaign;

import com.donateguard.campaign.CampaignDto.VerifiedCampaignDetail;
import com.donateguard.campaign.CampaignDto.VerifiedCampaignSummary;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/campaigns")
@RequiredArgsConstructor
public class CampaignController {

    private final CampaignService campaignService;

    @GetMapping
    public List<VerifiedCampaignSummary> list(@RequestParam(name = "q", required = false) String query) {
        return campaignService.list(query);
    }

    @GetMapping("/{id}")
    public VerifiedCampaignDetail getById(@PathVariable Long id) {
        return campaignService.getById(id);
    }
}
