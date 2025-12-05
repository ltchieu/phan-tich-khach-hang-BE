package com.example.customer_analysis.controller;

import com.example.customer_analysis.dto.response.*;
import com.example.customer_analysis.entity.Customer;
import com.example.customer_analysis.entity.Segment;
import com.example.customer_analysis.repository.CustomerRepository;
import com.example.customer_analysis.repository.SegmentRepository;
import com.example.customer_analysis.service.ClusteringService;
import com.example.customer_analysis.service.FileService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/analysis")
@AllArgsConstructor
@Slf4j
public class CustomerAnalysisController {

    @Autowired
    private FileService fileService;

    @Autowired
    private ClusteringService clusteringService;

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private SegmentRepository segmentRepository;

    // 1. Upload File
    @PostMapping("/upload")
    public ResponseEntity<?> uploadFile(@RequestParam("file") MultipartFile file) {
        try {
            UploadResponseDTO response = fileService.processFile(file);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("Error uploading file", e);

            Map<String, Object> errorResponse = new HashMap<>();
            errorResponse.put("error", "File upload failed");
            errorResponse.put("message", extractErrorMessage(e));
            errorResponse.put("status", HttpStatus.INTERNAL_SERVER_ERROR.value());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(errorResponse);
        }
    }

    // 2. Run Clustering
    @PostMapping("/cluster")
    public ResponseEntity<?> runClustering(
            @RequestParam("parquetPath") String parquetPath,
            @RequestParam(value = "numClusters", defaultValue = "4") int numClusters)
    {
        try {
            if (numClusters < 2 || numClusters > 10) {
                return ResponseEntity.badRequest()
                        .body("Number of clusters must be between 2 and 10");
            }

            ClusterResponseDTO response = clusteringService.performClustering(parquetPath, numClusters);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("Error during clustering", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body("Clustering failed: " + e.getMessage());
        }
    }

    // 3. Get Dashboard Data (with optional file filtering)
    @GetMapping("/dashboard")
    public ResponseEntity<?> getDashboard(@RequestParam(required = false) String fileName) {
        // Check if there's any customer data
        long totalCustomers = fileName != null ?
            customerRepository.findByFileName(fileName).size() :
            customerRepository.count();

        if (totalCustomers == 0) {
            Map<String, String> errorResponse = new HashMap<>();
            errorResponse.put("message", "No customer data available. Please upload and analyze a data file first.");
            errorResponse.put("suggestion", "Use Upload button to upload a CSV file, then run Cluster to perform analysis.");
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorResponse);
        }

        DashboardDTO dashboard = new DashboardDTO();
        dashboard.setFileName(fileName);
        dashboard.setTotalCustomers(totalCustomers);

        // Average spending
        Double avgSpending = fileName != null ?
            customerRepository.findAverageSpendingByFile(fileName) :
            customerRepository.findAverageSpending();
        dashboard.setAvgSpending(avgSpending != null ? avgSpending : 0.0);

        // Response rate
        Double responseRate = fileName != null ?
            customerRepository.findAverageResponseRateByFile(fileName) :
            customerRepository.findAverageResponseRate();
        dashboard.setMarketingResponseRate(responseRate != null ? responseRate : 0.0);

        // Segment distribution
        List<Object[]> segmentData = fileName != null ?
            customerRepository.findSegmentDistributionByFile(fileName) :
            customerRepository.findSegmentDistribution();
        Map<Integer, Long> segmentDistribution = segmentData.stream()
                .collect(Collectors.toMap(
                        row -> ((Number) row[0]).intValue(),
                        row -> (Long) row[1]
                ));
        dashboard.setSegmentDistribution(segmentDistribution);

        // Income by segment
        Map<String, Map<Integer, Long>> incomeBySegment = customerRepository.findIncomeBySegment()
                .stream()
                .collect(Collectors.groupingBy(
                        row -> (String) row[0],
                        Collectors.toMap(
                                row -> ((Number) row[1]).intValue(),
                                row -> (Long) row[2]
                        )
                ));
        dashboard.setIncomeBySegment(incomeBySegment);

        // Education by segment
        Map<String, Map<Integer, Long>> educationBySegment = customerRepository.findEducationBySegment()
                .stream()
                .collect(Collectors.groupingBy(
                        row -> (String) row[0],
                        Collectors.toMap(
                                row -> ((Number) row[1]).intValue(),
                                row -> (Long) row[2]
                        )
                ));
        dashboard.setEducationBySegment(educationBySegment);

        // Marital status by segment
        Map<String, Map<Integer, Long>> maritalBySegment = customerRepository.findMaritalStatusBySegment()
                .stream()
                .collect(Collectors.groupingBy(
                        row -> (String) row[0],
                        Collectors.toMap(
                                row -> ((Number) row[1]).intValue(),
                                row -> (Long) row[2]
                        )
                ));
        dashboard.setMaritalStatusBySegment(maritalBySegment);

        // Top segments
        List<Segment> topSegments = fileName != null ?
            segmentRepository.findTop3ByFileNameOrderByAvgSpendingDesc(fileName) :
            segmentRepository.findTop3ByOrderByAvgSpendingDesc();
        List<SegmentDTO> topSegmentDTOs = topSegments.stream()
                .map(segment -> SegmentDTO.builder()
                        .segmentId(segment.getSegmentId())
                        .segmentName(segment.getSegmentName())
                        .avgIncome(segment.getAvgIncome())
                        .avgSpending(segment.getAvgSpending())
                        .customerCount(segment.getCustomerCount())
                        .description(segment.getDescription())
                        .fileName(segment.getFileName())
                        .build())
                .collect(Collectors.toList());
        dashboard.setTopSegments(topSegmentDTOs);

        log.info("Dashboard generated for fileName: {}, totalCustomers: {}", fileName, totalCustomers);
        return ResponseEntity.ok(dashboard);
    }

    // 4. Get All Customers (with optional file filtering)
    @GetMapping("/customers")
    public ResponseEntity<?> getCustomers(
            @RequestParam(required = false) String fileName,
            @RequestParam(required = false) Integer segment,
            @RequestParam(required = false) String maritalStatus) {

        List<Customer> customers;

        // Priority: fileName + segment > fileName + maritalStatus > fileName only > other filters
        if (fileName != null && segment != null) {
            customers = customerRepository.findByFileNameAndSegment(fileName, segment);
        } else if (fileName != null && maritalStatus != null) {
            customers = customerRepository.findByFileNameAndMaritalStatus(fileName, maritalStatus);
        } else if (fileName != null) {
            customers = customerRepository.findByFileName(fileName);
        } else if (segment != null) {
            customers = customerRepository.findBySegment(segment);
        } else if (maritalStatus != null) {
            customers = customerRepository.findByMaritalStatus(maritalStatus);
        } else {
            customers = customerRepository.findAll();
        }

        if (customers.isEmpty()) {
            Map<String, String> errorResponse = new HashMap<>();
            errorResponse.put("message", "No customer data found with the specified criteria.");
            errorResponse.put("suggestion", "Please upload and analyze a data file using POST /analysis/upload then POST /analysis/cluster.");
            if (fileName != null) {
                errorResponse.put("fileName", fileName);
                errorResponse.put("note", "File '" + fileName + "' may not exist. Use GET /analysis/files to see available files.");
            }
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorResponse);
        }

        List<CustomerDTO> dtos = customers.stream()
                .map(this::convertToDTO)
                .collect(Collectors.toList());

        log.info("Retrieved {} customers (fileName: {}, segment: {}, maritalStatus: {})",
                dtos.size(), fileName, segment, maritalStatus);

        return ResponseEntity.ok(dtos);
    }

    // 5. Get Customer Details (Returns ALL fields for detailed view)
    @GetMapping("/customers/{id}")
    public ResponseEntity<CustomerDTO> getCustomerById(@PathVariable Integer id) {
        return customerRepository.findById(id)
                .map(this::convertToDetailDTO)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    // 6. Get All Segments (with optional file filtering)
    @GetMapping("/segments")
    public ResponseEntity<?> getSegments(
            @RequestParam(required = false) String fileName) {
        List<Segment> segments;

        if (fileName != null) {
            segments = segmentRepository.findByFileName(fileName);
            log.info("Segments found for file '{}': {}", fileName, segments.size());
        } else {
            segments = segmentRepository.findAll();
            log.info("All segments found: {}", segments.size());
        }

        if (segments.isEmpty()) {
            Map<String, String> errorResponse = new HashMap<>();
            errorResponse.put("message", "No segment data found. Please run clustering analysis first.");
            errorResponse.put("suggestion", "Upload a file using POST /analysis/upload, then run POST /analysis/cluster to generate segments.");
            if (fileName != null) {
                errorResponse.put("fileName", fileName);
                errorResponse.put("note", "No segments found for file '" + fileName + "'. Use GET /analysis/files to see available files.");
            }
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorResponse);
        }

        List<SegmentDTO> dtos = segments.stream()
                .map(this::convertToSegmentDTO)
                .collect(Collectors.toList());
        return ResponseEntity.ok(dtos);
    }

    // 7. Get Insights (with optional file filtering)
    @GetMapping("/insights")
    public ResponseEntity<?> getInsights(
            @RequestParam(required = false) String fileName) {
        List<InsightDTO> insights = new ArrayList<>();
        List<Segment> segments;

        if (fileName != null) {
            segments = segmentRepository.findByFileName(fileName);
            log.info("Generating insights for file: {}", fileName);
        } else {
            segments = segmentRepository.findAll();
            log.info("Generating insights for all segments");
        }

        if (segments.isEmpty()) {
            Map<String, String> errorResponse = new HashMap<>();
            errorResponse.put("message", "No segment data available to generate insights.");
            errorResponse.put("suggestion", "Please upload a file and run clustering analysis first using POST /analysis/upload then POST /analysis/cluster.");
            if (fileName != null) {
                errorResponse.put("fileName", fileName);
                errorResponse.put("note", "No segments found for file '" + fileName + "'. Use GET /analysis/files to see available files.");
            }
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorResponse);
        }

        for (Segment segment : segments) {
            InsightDTO insight = generateInsight(segment);
            insights.add(insight);
        }

        return ResponseEntity.ok(insights);
    }

    // 8. Get List of Available Files
    @GetMapping("/files")
    public ResponseEntity<List<String>> getAvailableFiles() {
        List<String> files = customerRepository.findDistinctFileNames();
        log.info("Found {} unique data files", files.size());
        return ResponseEntity.ok(files);
    }

    private CustomerDTO convertToDTO(Customer customer) {
        // Calculate aggregated metrics
        Double totalSpending = calculateTotalSpending(customer);
        Integer totalCampaignAccepted = calculateTotalCampaignAccepted(customer);

        return CustomerDTO.builder()
                .id(customer.getId())
                .education(customer.getEducation())
                .maritalStatus(customer.getMaritalStatus())
                .income(customer.getIncome())
                .segment(customer.getSegment())
                .fileName(customer.getFileName())
                .numWebPurchases(customer.getNumWebPurchases())
                .numCatalogPurchases(customer.getNumCatalogPurchases())
                .numStorePurchases(customer.getNumStorePurchases())
                .totalSpending(totalSpending)
                .totalCampaignAccepted(totalCampaignAccepted)
                .build();
    }

    /**
     * Converts Customer entity to CustomerDTO with ALL fields for detail view.
     * Used by /customers/{id} endpoint to provide complete customer information.
     */
    private CustomerDTO convertToDetailDTO(Customer customer) {
        Double totalSpending = calculateTotalSpending(customer);
        Integer totalCampaignAccepted = calculateTotalCampaignAccepted(customer);

        return CustomerDTO.builder()
                .id(customer.getId())
                .education(customer.getEducation())
                .maritalStatus(customer.getMaritalStatus())
                .income(customer.getIncome())
                .mntWines(customer.getMntWines())
                .mntFruits(customer.getMntFruits())
                .mntMeatProducts(customer.getMntMeatProducts())
                .mntFishProducts(customer.getMntFishProducts())
                .mntSweetProducts(customer.getMntSweetProducts())
                .mntGoldProds(customer.getMntGoldProds())
                .numWebPurchases(customer.getNumWebPurchases())
                .numCatalogPurchases(customer.getNumCatalogPurchases())
                .numStorePurchases(customer.getNumStorePurchases())
                .acceptedCmp1(customer.getAcceptedCmp1())
                .acceptedCmp2(customer.getAcceptedCmp2())
                .acceptedCmp3(customer.getAcceptedCmp3())
                .acceptedCmp4(customer.getAcceptedCmp4())
                .acceptedCmp5(customer.getAcceptedCmp5())
                .segment(customer.getSegment())
                .fileName(customer.getFileName())
                .totalSpending(totalSpending)
                .totalCampaignAccepted(totalCampaignAccepted)
                .build();
    }

    private Double calculateTotalSpending(Customer customer) {
        double total = 0.0;
        if (customer.getMntWines() != null) total += customer.getMntWines();
        if (customer.getMntFruits() != null) total += customer.getMntFruits();
        if (customer.getMntMeatProducts() != null) total += customer.getMntMeatProducts();
        if (customer.getMntFishProducts() != null) total += customer.getMntFishProducts();
        if (customer.getMntSweetProducts() != null) total += customer.getMntSweetProducts();
        if (customer.getMntGoldProds() != null) total += customer.getMntGoldProds();
        return total;
    }

    private Integer calculateTotalCampaignAccepted(Customer customer) {
        int total = 0;
        if (customer.getAcceptedCmp1() != null) total += customer.getAcceptedCmp1();
        if (customer.getAcceptedCmp2() != null) total += customer.getAcceptedCmp2();
        if (customer.getAcceptedCmp3() != null) total += customer.getAcceptedCmp3();
        if (customer.getAcceptedCmp4() != null) total += customer.getAcceptedCmp4();
        if (customer.getAcceptedCmp5() != null) total += customer.getAcceptedCmp5();
        return total;
    }

    private SegmentDTO convertToSegmentDTO(Segment segment) {
        // Build characteristics map with additional segment stats
        Map<String, Object> characteristics = new HashMap<>();
        characteristics.put("avgIncome", segment.getAvgIncome());
        characteristics.put("avgSpending", segment.getAvgSpending());
        characteristics.put("avgMntWines", segment.getAvgMntWines());
        characteristics.put("avgNumWebPurchases", segment.getAvgNumWebPurchases());
        characteristics.put("responseRate", segment.getResponseRate());
        characteristics.put("customerCount", segment.getCustomerCount());

        SegmentDTO dto = new SegmentDTO();
        dto.setSegmentId(segment.getSegmentId());
        dto.setSegmentName(segment.getSegmentName());
        dto.setDescription(segment.getDescription());
        dto.setCustomerCount(segment.getCustomerCount());
        dto.setAvgMntWines(segment.getAvgMntWines());
        dto.setAvgNumWebPurchases(segment.getAvgNumWebPurchases());
        dto.setAvgIncome(segment.getAvgIncome());
        dto.setAvgSpending(segment.getAvgSpending());
        dto.setResponseRate(segment.getResponseRate());
        dto.setFileName(segment.getFileName());
        dto.setCharacteristics(characteristics);
        return dto;
    }

    private InsightDTO generateInsight(Segment segment) {
        InsightDTO insight = new InsightDTO();
        insight.setSegmentId(segment.getSegmentId());
        insight.setSegmentName(segment.getSegmentName());
        insight.setFileName(segment.getFileName());
        insight.setCharacteristics(segment.getDescription());

        List<String> recommendations = new ArrayList<>();

        // Generate strategy based on segment characteristics
        if (segment.getAvgIncome() > 75000 && segment.getAvgSpending() > 1000) {
            insight.setStrategy("Tập trung vào sản phẩm cao cấp");
            recommendations.add("Nhắm mục tiêu với các chiến dịch sản phẩm cao cấp");
            recommendations.add("Cung cấp các ưu đãi độc quyền và chương trình khách hàng thân thiết");
            recommendations.add("Tập trung vào chất lượng hơn là giá cả trong thông điệp");
        } else if (segment.getResponseRate() < 8) {
            insight.setStrategy("Chiến dịch tái kích hoạt khách hàng");
            recommendations.add("Sử dụng các chương trình khuyến mãi mạnh hơn");
            recommendations.add("Thử nghiệm các kênh giao tiếp khác nhau");
            recommendations.add("Cá nhân hóa thông điệp dựa trên lịch sử mua hàng");
        } else {
            insight.setStrategy("Chiến lược Marketing tiêu chuẩn");
            recommendations.add("Tiếp tục các chiến lược marketing hiện tại");
            recommendations.add("Theo dõi các chỉ số tương tác thường xuyên");
        }

        insight.setRecommendations(recommendations);
        return insight;
    }

    private String extractErrorMessage(Throwable e) {
        // Tìm lỗi gốc (root cause)
        Throwable rootCause = e;
        while (rootCause.getCause() != null) {
            rootCause = rootCause.getCause();
        }

        // Nếu là lỗi "file already exists" thì báo rõ
        if (rootCause instanceof org.apache.hadoop.fs.FileAlreadyExistsException) {
            return "File already exists: " + rootCause.getMessage();
        }

        // Trả về message mặc định
        return rootCause.getClass().getSimpleName() + ": " + rootCause.getMessage();
    }
}
