package edu.rice.mea.icr.service;

import edu.rice.mea.icr.auth.UserAuthRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;

@Service
public class JobFileStaging {

    private final String baseDir;
    private final UserAuthRepository userAuthRepository;

    @Autowired
    public JobFileStaging(DocIntelligenceProperties props, UserAuthRepository userAuthRepository) {
        this.baseDir = props.getBaseDIR();
        this.userAuthRepository = userAuthRepository;
    }

    /**
     * Copies any uploaded bytes to {@code baseDir/username/.job-staging/jobId/}
     * on the request thread so the async worker can read them after logout.
     */
    public JobPayload stage(int userId, String jobId, MultipartFile file, MultipartFile[] files) throws IOException {
        boolean hasSingle = file != null && !file.isEmpty();
        boolean hasMulti = false;
        if (files != null) {
            for (MultipartFile f : files) {
                if (f != null && !f.isEmpty()) {
                    hasMulti = true;
                    break;
                }
            }
        }
        if (!hasSingle && !hasMulti) {
            return JobPayload.empty();
        }

        String username = userAuthRepository.findUsernameByUserId(userId);
        if (username == null) {
            throw new IllegalArgumentException("User not found: " + userId);
        }
        Path stagingDir = edu.rice.mea.icr.auth.UsernameRules.resolveUserDir(baseDir, username)
                .resolve(".job-staging").resolve(jobId);
        Files.createDirectories(stagingDir);

        DiskStoredMultipartFile stagedSingle = hasSingle ? save(file, stagingDir) : null;
        MultipartFile[] stagedMulti = new MultipartFile[files != null ? files.length : 0];
        if (files != null) {
            for (int i = 0; i < files.length; i++) {
                MultipartFile f = files[i];
                stagedMulti[i] = (f != null && !f.isEmpty()) ? save(f, stagingDir) : f;
            }
        }
        return new JobPayload(stagedSingle, stagedMulti, stagingDir);
    }

    public void cleanup(JobPayload payload) {
        if (payload == null || !payload.hasStagingDir()) return;
        try (Stream<Path> walk = Files.walk(payload.stagingDir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private static DiskStoredMultipartFile save(MultipartFile file, Path dir) throws IOException {
        String original = file.getOriginalFilename();
        String safeName = (original != null && !original.isBlank()) ? original.replace("..", "_") : "upload";
        Path dest = dir.resolve(UUID.randomUUID() + "_" + safeName);
        try (var in = file.getInputStream()) {
            Files.copy(in, dest, StandardCopyOption.REPLACE_EXISTING);
        }
        return new DiskStoredMultipartFile(dest, original, file.getContentType());
    }
}
