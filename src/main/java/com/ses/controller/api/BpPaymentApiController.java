package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.dto.bp.BpPaymentTreeDto;
import com.ses.entity.BpPayment;
import com.ses.service.BpPaymentService;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.ContractCostVisibility;
import com.ses.service.security.MenuAccessService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api")
public class BpPaymentApiController {

    @Autowired
    private BpPaymentService bpPaymentService;

    @Autowired
    private AuthorizationService authorizationService;

    @Autowired
    private MenuAccessService menuAccessService;

    /**
     * パスは勤怠配下だが、中身は請求画面だけが使うBP支払（原価から計算した支払額）。
     * 勤怠を開けるだけの人（HR）へ原価を出さないため、請求画面と原価閲覧の両方を求める（#1869）。
     */
    private void assertBpPaymentAllowed() {
        if (!menuAccessService.canCurrentUserOpenPath("/invoice")
                || !ContractCostVisibility.canViewCurrent(authorizationService)) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    @GetMapping("/work-records/{id}/bp-payments")
    public ApiResult<List<BpPaymentTreeDto>> getTree(@PathVariable Long id) {
        assertBpPaymentAllowed();
        return ApiResult.success(bpPaymentService.getTreeByWorkRecordId(id));
    }

    @PostMapping("/work-records/{id}/bp-payments")
    public ApiResult<BpPayment> addLayer(@PathVariable Long id, @RequestBody BpPayment bpPayment) {
        assertBpPaymentAllowed();
        // 税・支払・受領確認・写しは専用の処理だけが決める。画面が送る項目だけを受け取る（#1869）。
        BpPayment layer = new BpPayment();
        layer.setWorkRecordId(id);
        layer.setParentPaymentId(bpPayment.getParentPaymentId());
        layer.setLayerOrder(bpPayment.getLayerOrder());
        layer.setBpCompanyId(bpPayment.getBpCompanyId());
        layer.setPayeeCompanyName(bpPayment.getPayeeCompanyName());
        layer.setCompanyBearsPaymentFlag(bpPayment.getCompanyBearsPaymentFlag());
        layer.setCostCenterId(bpPayment.getCostCenterId());
        layer.setAmount(bpPayment.getAmount());
        layer.setRemarks(bpPayment.getRemarks());
        layer.setStatus(bpPayment.getStatus());
        return ApiResult.success(bpPaymentService.addLayer(layer));
    }

    /**
     * BP支払階層の編集用API。
     * invoiceメニューの権限境界に含めるため /api/invoices 配下に置く。
     * 支払ステータス更新は InvoiceApiController の /api/invoices/bp-payments/{id} を使う。
     */
    @PutMapping("/invoices/bp-payments/{id}/layer")
    public ApiResult<BpPayment> updateLayer(@PathVariable Long id, @RequestBody BpPayment bpPayment) {
        return ApiResult.success(bpPaymentService.updateLayer(id, bpPayment));
    }

    @DeleteMapping("/invoices/bp-payments/{id}/layer")
    public ApiResult<?> deleteLayer(@PathVariable Long id) {
        bpPaymentService.deleteLayer(id);
        return ApiResult.success(null);
    }
}
