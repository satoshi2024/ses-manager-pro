package com.ses.controller.page.gl;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/** 会計帳簿（general-ledger）の画面コントローラー。 */
@Controller
@RequestMapping("/general-ledger")
public class GlPageController {

    @GetMapping({"", "/"})
    public String root() {
        return "redirect:/general-ledger/entries";
    }

    @GetMapping("/settings")
    public String settings() {
        return "general-ledger/settings";
    }

    @GetMapping("/entries")
    public String entries() {
        return "general-ledger/entries";
    }

    @GetMapping("/books")
    public String books() {
        return "general-ledger/books";
    }

    @GetMapping("/bank-statements")
    public String bankStatements() {
        return "general-ledger/bank-statements";
    }

    @GetMapping("/comparison")
    public String comparison() {
        return "general-ledger/comparison";
    }

    @GetMapping("/switch")
    public String switchBooks() {
        return "general-ledger/switch";
    }

    @GetMapping("/fixed-assets")
    public String fixedAssets() {
        return "general-ledger/fixed-assets";
    }

    @GetMapping("/year-end")
    public String yearEnd() {
        return "general-ledger/year-end";
    }

    @GetMapping("/etax")
    public String etax() {
        return "general-ledger/etax";
    }

    @GetMapping("/eltax")
    public String eltax() {
        return "general-ledger/eltax";
    }

    @GetMapping("/closing")
    public String closing() {
        return "general-ledger/closing";
    }

    @GetMapping("/documents")
    public String documents() {
        return "general-ledger/documents";
    }
}
