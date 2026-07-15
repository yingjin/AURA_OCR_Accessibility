package edu.rice.mea.icr.service;

import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Upload data copied to disk before the submit HTTP response returns.
 * Background jobs read from these paths instead of the request-scoped
 * {@link org.springframework.web.multipart.MultipartFile} buffers.
 */
public class JobPayload {

    public final MultipartFile singleFile;
    public final MultipartFile[] files;
    public final Path stagingDir;

    public JobPayload(MultipartFile singleFile, MultipartFile[] files, Path stagingDir) {
        this.singleFile = singleFile;
        this.files = files != null ? files : new MultipartFile[0];
        this.stagingDir = stagingDir;
    }

    public static JobPayload empty() {
        return new JobPayload(null, new MultipartFile[0], null);
    }

    public MultipartFile[] nonEmptyFiles() {
        List<MultipartFile> out = new ArrayList<>();
        for (MultipartFile f : files) {
            if (f != null && !f.isEmpty()) out.add(f);
        }
        return out.toArray(new MultipartFile[0]);
    }

    public boolean hasStagingDir() {
        return stagingDir != null;
    }
}
