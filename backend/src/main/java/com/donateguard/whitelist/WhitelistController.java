package com.donateguard.whitelist;

import com.donateguard.whitelist.WhitelistDto.OfficialWhitelistResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/whitelists")
@RequiredArgsConstructor
public class WhitelistController {

    private final WhitelistService whitelistService;

    @GetMapping
    public List<OfficialWhitelistResponse> list(@RequestParam(name = "q", required = false) String query) {
        return whitelistService.listActive(query);
    }
}
