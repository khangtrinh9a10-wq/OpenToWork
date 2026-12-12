package com.donateguard.whitelist;

import com.donateguard.whitelist.WhitelistDto.OfficialWhitelistResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class WhitelistService {

    private final OfficialWhitelistRepository repository;

    @Transactional(readOnly = true)
    public List<OfficialWhitelistResponse> listActive(String query) {
        List<OfficialWhitelist> rows = (query == null || query.isBlank())
                ? repository.findByIsActiveTrueOrderByOrganizationNameAsc()
                : repository.searchActive(query.trim());
        return rows.stream().map(OfficialWhitelistResponse::from).toList();
    }
}
