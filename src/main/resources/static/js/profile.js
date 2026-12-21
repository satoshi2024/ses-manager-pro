$(document).ready(function() {
    $('#open-password-modal').on('click', function(e) {
        e.preventDefault();
        // data-bs-auto-close="outside" のアカウントメニューを、モーダルの裏に開いたままにしない
        var dropdownToggle = document.getElementById('profileDropdown');
        if (dropdownToggle && window.bootstrap && bootstrap.Dropdown) {
            var dropdown = bootstrap.Dropdown.getInstance(dropdownToggle);
            if (dropdown) dropdown.hide();
        }
        $('#pw-current').val('');
        $('#pw-new').val('');
        $('#pw-confirm').val('');
        var modal = new bootstrap.Modal(document.getElementById('passwordChangeModal'));
        modal.show();
    });

    $('#btn-save-password').on('click', function() {
        var currentPassword = $('#pw-current').val();
        var newPassword = $('#pw-new').val();
        var confirmPassword = $('#pw-confirm').val();

        if (newPassword !== confirmPassword) {
            SES.toast.error(SES.i18n.t('profile.msg.passwordMismatch'));
            return;
        }

        SES.api.put('/api/profile/password', {
            currentPassword: currentPassword,
            newPassword: newPassword
        }).then(function(result) {
            if (result) {
                bootstrap.Modal.getInstance(document.getElementById('passwordChangeModal')).hide();
                SES.toast.success(SES.i18n.t('profile.msg.passwordChanged'));
            }
        }).catch(function(e) {
            // エラーはSES.api._fetchが処理するため握り潰す
        });
    });
});
