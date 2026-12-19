package com.example.backend.record;

import com.example.backend.security.CurrentUser;
import lombok.AllArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 私有图片读取入口，受 JWT 拦截器保护；静态资源不会映射 records 目录当私有模式开启时。 */
@RestController
@RequestMapping("/api/records/images")
@AllArgsConstructor
public class RecordImageAccessController {
    private final RecordImageAccessService accessService;

    @GetMapping("/{storageName}/content")
    public ResponseEntity<Resource> content(@PathVariable String storageName) {
        RecordImageAccessService.ImageContent content = accessService.open(CurrentUser.id(), storageName);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.contentType()))
                .contentLength(content.sizeBytes())
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline().build().toString())
                .body(content.resource());
    }
}
