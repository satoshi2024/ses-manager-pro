package com.ses.mapper.gl;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ses.entity.gl.GlEntryAttachment;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface GlEntryAttachmentMapper extends BaseMapper<GlEntryAttachment> {

    @Select("SELECT stored_name FROM t_gl_entry_attachment WHERE stored_name IS NOT NULL AND stored_name <> ''")
    List<String> selectAllStoredNames();
}
