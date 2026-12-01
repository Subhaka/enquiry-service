package com.villaagency.enquiry_service.service;

import com.villaagency.enquiry_service.dto.EnquiryRequest;
import com.villaagency.enquiry_service.entity.Enquiry;
import com.villaagency.enquiry_service.entity.EnquiryStatus;
import com.villaagency.enquiry_service.exception.ResourceNotFoundException;
import com.villaagency.enquiry_service.repository.EnquiryRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class EnquiryService {

    private final EnquiryRepository repository;
    private final RestClient propertyRestClient;
    private final RestClient lambdaRestClient;
    private final String lambdaFunctionUrl;

    public EnquiryService(
            EnquiryRepository repository,
            @Value("${property.service.url:http://localhost:8081}") String propertyServiceUrl,
            @Value("${aws.lambda.notification.url:}") String lambdaFunctionUrl) {
        this.repository = repository;
        this.propertyRestClient = RestClient.create(propertyServiceUrl);
        this.lambdaRestClient = RestClient.create();
        this.lambdaFunctionUrl = lambdaFunctionUrl;
    }

    public Enquiry createEnquiry(EnquiryRequest request) {
        Map<String, Object> propertyDetails = fetchAndValidateProperty(request.getPropertyId());

        Enquiry enquiry = new Enquiry();
        enquiry.setPropertyId(request.getPropertyId());
        enquiry.setCustomerName(request.getCustomerName());
        enquiry.setCustomerEmail(request.getCustomerEmail());
        enquiry.setContactNumber(request.getContactNumber());
        enquiry.setPreferredViewingDateTime(request.getPreferredViewingDateTime());
        enquiry.setMessage(request.getMessage());

        Enquiry saved = repository.save(enquiry);

        long totalEnquiries = repository.countByPropertyId(saved.getPropertyId());
        if (totalEnquiries == 11) {
            triggerHighDemandNotification(saved.getPropertyId(), totalEnquiries, propertyDetails);
        }

        return saved;
    }

    public List<Enquiry> getAllEnquiries() {
        return repository.findAll();
    }

    public Enquiry getEnquiryById(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Enquiry not found with id: " + id));
    }

    public List<Enquiry> getEnquiriesByPropertyId(Long propertyId) {
        return repository.findByPropertyId(propertyId);
    }

    public Enquiry updateEnquiryStatus(Long id, EnquiryStatus newStatus) {
        if (newStatus == null) {
            throw new IllegalArgumentException("Enquiry status must not be null");
        }
        Enquiry existing = getEnquiryById(id);
        existing.setStatus(newStatus);
        return repository.save(existing);
    }

    private Map<String, Object> fetchAndValidateProperty(Long propertyId) {
        try {
            return propertyRestClient.get()
                    .uri("/api/properties/{id}", propertyId)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode() == HttpStatus.NOT_FOUND) {
                throw new ResourceNotFoundException("Property not found with id: " + propertyId);
            }
            throw ex;
        }
    }

    private void triggerHighDemandNotification(
            Long propertyId, long count, Map<String, Object> propertyDetails) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", "HIGH_DEMAND_PROPERTY_ALERT");
        payload.put("propertyId", propertyId);
        payload.put("propertyTitle", propertyDetails != null ? propertyDetails.get("title") : "Unknown");
        payload.put("location", propertyDetails != null ? propertyDetails.get("location") : "Unknown");
        payload.put("agentId", propertyDetails != null ? propertyDetails.get("agentId") : null);
        payload.put("enquiryCount", count);
        payload.put("triggeredAt", Instant.now().toString());

        if (lambdaFunctionUrl == null || lambdaFunctionUrl.isBlank()) {
            System.out.println("HIGH DEMAND ALERT (Lambda URL not set): " + payload);
            return;
        }

        try {
            String response = lambdaRestClient.post()
                    .uri(lambdaFunctionUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(String.class);
            System.out.println("AWS Lambda High-Demand Alert sent successfully: " + response);
        } catch (Exception ex) {
            System.err.println("Failed to invoke AWS Lambda alert for property " + propertyId + ": " + ex.getMessage());
        }
    }
}