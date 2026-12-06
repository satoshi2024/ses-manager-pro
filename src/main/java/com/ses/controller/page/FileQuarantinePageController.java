package com.ses.controller.page;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/** 隔離中のファイルの画面（管理者だけ）。データは {@code /api/file-quarantine} から読む。 */
@Controller
@RequestMapping("/file-quarantine")
public class FileQuarantinePageController {

    @GetMapping({"", "/list"})
    public String list() {
        return "file-quarantine/list";
    }
}
