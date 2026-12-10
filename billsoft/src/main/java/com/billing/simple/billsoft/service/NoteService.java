package com.billing.simple.billsoft.service;

import com.billing.simple.billsoft.entities.Note;
import com.billing.simple.billsoft.repo.NoteRepository;
import com.billing.simple.billsoft.security.TenantContext;
import com.billing.simple.billsoft.security.TenantSecurityException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;

@Service
public class NoteService {
    private final NoteRepository noteRepository;

    private final com.billing.simple.billsoft.repo.CustomerRepository customerRepository;

    public NoteService(NoteRepository noteRepository,
            com.billing.simple.billsoft.repo.CustomerRepository customerRepository) {
        this.noteRepository = noteRepository;
        this.customerRepository = customerRepository;
    }

    private Long resolveFirmId(Long explicitFirmId) {
        Long authoritativeFirmId = TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null && explicitFirmId != null && !authoritativeFirmId.equals(explicitFirmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        Long target = authoritativeFirmId != null ? authoritativeFirmId : explicitFirmId;
        return target;
    }

    public List<Note> getAll() {
        Long firmId = TenantContext.getCurrentFirmId();
        if (firmId == null || firmId <= 0) {
            throw new TenantSecurityException("Active firm context is required");
        }
        return noteRepository.findByFirmId(firmId);
    }

    public List<Note> getByFirm(Long firmId) {
        Long authoritativeFirmId = TenantContext.getCurrentFirmId();
        if (authoritativeFirmId != null && firmId != null && !authoritativeFirmId.equals(firmId)) {
            throw new TenantSecurityException("Cross-firm access prohibited");
        }
        Long target = authoritativeFirmId != null ? authoritativeFirmId : firmId;
        if (target == null || target <= 0) {
            throw new TenantSecurityException("Active firm context is required");
        }
        return noteRepository.findByFirmId(target);
    }

    public static int countCodePoints(String s) {
        if (s == null)
            return 0;
        return s.codePointCount(0, s.length());
    }

    private void validateNote(Note note) {
        if (note == null) {
            throw new IllegalArgumentException("Note payload cannot be null");
        }
        if (note.getTitle() == null || note.getTitle().trim().isEmpty()) {
            throw new IllegalArgumentException("Note title is required.");
        }
        if (countCodePoints(note.getTitle()) > 200) {
            throw new IllegalArgumentException("Note title cannot exceed 200 characters.");
        }
        if (note.getContent() != null && countCodePoints(note.getContent()) > 50000) {
            throw new IllegalArgumentException("Note content cannot exceed 50,000 characters.");
        }
        if (note.getTags() != null && countCodePoints(note.getTags()) > 1000) {
            throw new IllegalArgumentException("Note tags cannot exceed 1,000 characters.");
        }
    }

    public Note create(Note note) {
        validateNote(note);
        Long authoritativeFirmId = TenantContext.getCurrentFirmId();
        if (authoritativeFirmId == null || authoritativeFirmId <= 0) {
            throw new TenantSecurityException("Active firm context is required");
        }
        if (note.getFirmId() != null && !authoritativeFirmId.equals(note.getFirmId())) {
            throw new TenantSecurityException("Cross-firm note creation prohibited");
        }
        note.setFirmId(authoritativeFirmId);
        if (note.getCustomerId() != null) {
            if (!customerRepository.existsByIdAndFirmId(note.getCustomerId(), authoritativeFirmId)) {
                throw new TenantSecurityException(
                        "Referenced customer does not belong to the current firm");
            }
        }
        return noteRepository.save(note);
    }

    @Transactional
    public Note update(Long id, Note updated) {
        validateNote(updated);
        Long authoritativeFirmId = TenantContext.getCurrentFirmId();
        if (authoritativeFirmId == null || authoritativeFirmId <= 0) {
            throw new TenantSecurityException("Active firm context is required");
        }
        if (updated.getFirmId() != null && !authoritativeFirmId.equals(updated.getFirmId())) {
            throw new TenantSecurityException("Cross-firm note update prohibited");
        }
        Note n = noteRepository.findByIdAndFirmId(id, authoritativeFirmId)
                .orElseThrow(() -> new IllegalArgumentException("Note not found"));

        if (updated.getCustomerId() != null) {
            Long targetFid = n.getFirmId() != null ? n.getFirmId() : authoritativeFirmId;
            if (targetFid != null && !customerRepository.existsByIdAndFirmId(updated.getCustomerId(), targetFid)) {
                throw new TenantSecurityException(
                        "Referenced customer does not belong to the current firm");
            }
            n.setCustomerId(updated.getCustomerId());
        } else {
            n.setCustomerId(null);
        }

        n.setTitle(updated.getTitle());
        n.setContent(updated.getContent());
        n.setTags(updated.getTags());
        // Do NOT allow changing firmId
        return noteRepository.save(n);
    }

    @Transactional
    public boolean delete(Long id) {
        Long firmId = TenantContext.getCurrentFirmId();
        if (firmId == null || firmId <= 0) {
            throw new TenantSecurityException("Active firm context is required");
        }
        if (!noteRepository.existsByIdAndFirmId(id, firmId))
            return false;
        noteRepository.deleteByIdAndFirmId(id, firmId);
        return true;
    }
}
