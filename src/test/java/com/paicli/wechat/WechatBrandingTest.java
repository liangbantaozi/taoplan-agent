package com.paicli.wechat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WechatBrandingTest {
    @Test
    void processHelpUsesTaoPlanAgentLaunchCommands() {
        String help = WechatCommandMain.helpText();
        String startHint = WechatCommandMain.startHintText();

        assertTrue(help.contains("TaoPlanAgent 微信通道"), help);
        assertTrue(help.contains(".\\run-taoplan.ps1 wechat setup"), help);
        assertTrue(startHint.contains("target/tao-plan-agent-1.0-SNAPSHOT.jar"), startHint);
        assertFalse(help.contains("PaiCLI"), help);
        assertFalse(help.contains("paicli wechat"), help);
        assertFalse(startHint.contains("paicli-1.0-SNAPSHOT.jar"), startHint);
    }

    @Test
    void inWechatHelpUsesTaoPlanAgentBrand() {
        String help = WechatMessageLoop.helpText();

        assertTrue(help.contains("TaoPlanAgent 微信通道命令"), help);
        assertFalse(help.contains("PaiCLI"), help);
        assertFalse(help.contains("paicli wechat"), help);
    }
}
