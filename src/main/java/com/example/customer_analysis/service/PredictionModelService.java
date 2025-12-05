package com.example.customer_analysis.service;

import com.example.customer_analysis.config.MLConfig;
import com.example.customer_analysis.dto.request.PredictionRequest;
import com.example.customer_analysis.dto.request.TrainPredictionModelRequest;
import com.example.customer_analysis.dto.response.PredictionResponse;
import com.example.customer_analysis.dto.response.TrainPredictionModelResponse;
import com.example.customer_analysis.entity.Customer;
import com.example.customer_analysis.entity.MLModel;
import com.example.customer_analysis.entity.Prediction;
import com.example.customer_analysis.entity.Segment;
import com.example.customer_analysis.repository.CustomerRepository;
import com.example.customer_analysis.repository.MLModelRepository;
import com.example.customer_analysis.repository.PredictionRepository;
import com.example.customer_analysis.repository.SegmentRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import smile.classification.RandomForest;
import smile.data.DataFrame;
import smile.data.formula.Formula;

import java.io.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
@Slf4j
public class PredictionModelService {

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private MLModelRepository mlModelRepository;

    @Autowired
    private PredictionRepository predictionRepository;

    @Autowired
    private SegmentRepository segmentRepository;

    @Autowired
    private MLConfig mlConfig;

    private final ObjectMapper objectMapper = new ObjectMapper();

    public TrainPredictionModelResponse trainPredictionModel(TrainPredictionModelRequest request) {
        long startTime = System.currentTimeMillis();

        try {
            log.info("=== Bước 1: Lấy dữ liệu từ database ===");
            List<Customer> customers = customerRepository.findAll();

            if (customers.isEmpty()) {
                throw new IllegalStateException("Không tìm thấy dữ liệu khách hàng trong database.");
            }

            // Filter customers that already have segments assigned
            List<Customer> labeledCustomers = customers.stream()
                    .filter(c -> c.getSegment() != null)
                    .toList();

            if (labeledCustomers.isEmpty()) {
                throw new IllegalStateException("Không có khách hàng nào được phân khúc. Vui lòng chạy phân cụm trước.");
            }

            log.info("Tìm thấy {} khách hàng đã được phân khúc", labeledCustomers.size());

            log.info("=== Bước 2: Tiền xử lý dữ liệu ===");
            List<String> features = request.getFeatures() != null && !request.getFeatures().isEmpty()
                    ? request.getFeatures()
                    : getDefaultFeatures();

            // Calculate normalization parameters
            Map<String, MinMaxValues> normalizationParams = calculateNormalizationParams(labeledCustomers, features);

            // Prepare training data
            int numSamples = labeledCustomers.size();
            int numFeatures = features.size();
            double[][] X = new double[numSamples][numFeatures];
            int[] y = new int[numSamples];

            for (int i = 0; i < numSamples; i++) {
                Customer customer = labeledCustomers.get(i);
                y[i] = customer.getSegment();

                for (int j = 0; j < numFeatures; j++) {
                    String feature = features.get(j);
                    double value = extractFeatureValue(customer, feature);
                    MinMaxValues minMax = normalizationParams.get(feature);
                    X[i][j] = normalize(value, minMax.min, minMax.max);
                }
            }

            // Count segments
            Set<Integer> uniqueSegments = new HashSet<>();
            for (int label : y) {
                uniqueSegments.add(label);
            }
            int numSegments = uniqueSegments.size();
            log.info("Tìm thấy {} phân khúc", numSegments);

            log.info("=== Bước 3: Huấn luyện mô hình Random Forest ===");

            // Train Random Forest with optimized parameters
            int ntrees = 100;  // Number of trees

            // Create Formula for classification
            Formula formula = Formula.lhs("segment");

            // Create DataFrame with features and labels
            String[] featureNames = features.toArray(new String[0]);
            DataFrame data = DataFrame.of(X, featureNames);

            // Add target column
            int[][] targetArray = new int[numSamples][1];
            for (int i = 0; i < numSamples; i++) {
                targetArray[i][0] = y[i];
            }
            DataFrame targetDf = DataFrame.of(targetArray, "segment");
            DataFrame fullData = data.merge(targetDf);

            // Train Random Forest
            RandomForest model = RandomForest.fit(formula, fullData);

            log.info("Random Forest trained: {} trees", ntrees);

            // Calculate training accuracy
            int correct = 0;
            for (int i = 0; i < numSamples; i++) {
                var row = fullData.get(i);
                int predicted = model.predict(row);
                if (predicted == y[i]) {
                    correct++;
                }
            }
            double accuracy = (correct * 100.0) / numSamples;
            log.info("Training accuracy: {}%", String.format("%.2f", accuracy));

            log.info("=== Bước 4: Lưu mô hình ===");
            String modelId = UUID.randomUUID().toString();
            PredictionModelData modelData = new PredictionModelData();
            modelData.randomForest = model;
            modelData.features = features;
            modelData.normalizationParams = normalizationParams;
            modelData.numSegments = numSegments;

            String modelPath = saveModel(modelData, modelId);

            // Save model metadata to database
            MLModel mlModel = new MLModel();
            mlModel.setModelId(modelId);
            mlModel.setModelName(request.getModelName() != null
                    ? request.getModelName()
                    : "RandomForest_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")));
            mlModel.setModelType("RANDOM_FOREST");
            mlModel.setModelPath(modelPath);
            mlModel.setTrainingDataSize(labeledCustomers.size());
            mlModel.setFeatures(objectMapper.writeValueAsString(features));
            mlModel.setTrainedAt(LocalDateTime.now());
            mlModel.setTrainingTimeMs(System.currentTimeMillis() - startTime);
            mlModel.setIsActive(true);

            // Deactivate old active models
            mlModelRepository.findFirstByIsActiveTrueOrderByTrainedAtDesc()
                    .ifPresent(old -> {
                        old.setIsActive(false);
                        mlModelRepository.save(old);
                    });

            mlModelRepository.save(mlModel);

            log.info("✅ Huấn luyện mô hình Random Forest hoàn tất trong {}ms", mlModel.getTrainingTimeMs());

            return TrainPredictionModelResponse.builder()
                    .modelId(modelId)
                    .modelName(mlModel.getModelName())
                    .trainingDataSize(labeledCustomers.size())
                    .numSegments(numSegments)
                    .accuracy(accuracy)
                    .modelPath(modelPath)
                    .trainedAt(mlModel.getTrainedAt())
                    .trainingTimeMs(mlModel.getTrainingTimeMs())
                    .build();

        } catch (Exception e) {
            log.error("Lỗi khi huấn luyện mô hình dự đoán", e);
            throw new RuntimeException("Không thể huấn luyện mô hình dự đoán: " + e.getMessage(), e);
        }
    }

    public PredictionResponse predictSegment(PredictionRequest request) {
        try {
            log.info("=== Đang dự đoán phân khúc cho khách hàng mới ===");

            // Load active model
            MLModel mlModel = mlModelRepository.findFirstByIsActiveTrueOrderByTrainedAtDesc()
                    .orElseThrow(() -> new IllegalStateException("Không tìm thấy mô hình đang hoạt động. Vui lòng huấn luyện mô hình trước."));

            String modelId = mlModel.getModelId();

            // Load model data
            PredictionModelData modelData = loadModel(mlModel.getModelPath());

            // Extract features from request
            double[] inputFeatures = extractFeatures(request, modelData.features, modelData.normalizationParams);

            // Create DataFrame from input features for prediction
            double[][] inputMatrix = new double[1][inputFeatures.length];
            inputMatrix[0] = inputFeatures;
            DataFrame inputDf = DataFrame.of(inputMatrix, modelData.features.toArray(new String[0]));
            var inputRow = inputDf.get(0);

            // Predict using Random Forest
            int predictedSegment = modelData.randomForest.predict(inputRow);

            // Get posterior probabilities (tree voting distribution)
            int[] votes = new int[modelData.numSegments + 1]; // +1 to accommodate all segment IDs
            var trees = modelData.randomForest.trees();
            int ntrees = trees.length;

            for (var tree : trees) {
                int vote = tree.predict(inputRow);
                if (vote >= 0 && vote < votes.length) {
                    votes[vote]++;
                }
            }

            // Calculate confidence as percentage of trees agreeing with prediction
            double confidence = (double) votes[predictedSegment] / ntrees;

            // Calculate probabilities for all segments
            Map<String, Object> probabilities = new HashMap<>();
            Map<Integer, Double> segmentProbabilities = new HashMap<>();

            for (int i = 0; i < votes.length; i++) {
                if (votes[i] > 0) {
                    segmentProbabilities.put(i, (double) votes[i] / ntrees);
                }
            }
            probabilities.put("segments", segmentProbabilities);
            probabilities.put("votes", votes);

            // Get segment information
            Optional<Segment> segmentOpt = segmentRepository.findBySegmentId(predictedSegment);
            String segmentName = "Phân khúc " + predictedSegment;
            String segmentDescription = "Phân khúc khách hàng " + predictedSegment;
            String recommendation = generateRecommendation(predictedSegment, segmentOpt.orElse(null));

            if (segmentOpt.isPresent()) {
                Segment segment = segmentOpt.get();
                segmentName = segment.getSegmentName();
                segmentDescription = segment.getDescription();
            }

            // Calculate feature importance from Random Forest
            Map<String, Double> featureImportance = calculateFeatureImportanceFromRF(
                    modelData.randomForest,
                    modelData.features
            );

            // Save prediction to database
            String predictionId = UUID.randomUUID().toString();
            Prediction prediction = new Prediction();
            prediction.setPredictionId(predictionId);
            prediction.setModelId(modelId);
            prediction.setPredictedSegment(predictedSegment);
            prediction.setConfidence(confidence);
            prediction.setInputData(objectMapper.writeValueAsString(request));
            prediction.setProbabilities(objectMapper.writeValueAsString(probabilities));
            prediction.setPredictedAt(LocalDateTime.now());

            predictionRepository.save(prediction);

            log.info("✅ Dự đoán hoàn tất: phân khúc={}, độ tin cậy={}%", predictedSegment, String.format("%.2f", confidence * 100));

            return PredictionResponse.builder()
                    .predictionId(predictionId)
                    .predictedSegment(predictedSegment)
                    .segmentName(segmentName)
                    .segmentDescription(segmentDescription)
                    .confidence(confidence)
                    .probabilities(probabilities)
                    .featureImportance(featureImportance)
                    .predictedAt(LocalDateTime.now())
                    .recommendation(recommendation)
                    .build();

        } catch (Exception e) {
            log.error("Lỗi khi thực hiện dự đoán", e);
            throw new RuntimeException("Không thể thực hiện dự đoán: " + e.getMessage(), e);
        }
    }

    private Map<String, MinMaxValues> calculateNormalizationParams(List<Customer> customers, List<String> features) {
        Map<String, MinMaxValues> params = new HashMap<>();

        for (String feature : features) {
            MinMaxValues minMax = new MinMaxValues();
            minMax.min = Double.MAX_VALUE;
            minMax.max = Double.MIN_VALUE;

            for (Customer customer : customers) {
                double value = extractFeatureValue(customer, feature);
                minMax.min = Math.min(minMax.min, value);
                minMax.max = Math.max(minMax.max, value);
            }

            params.put(feature, minMax);
            log.debug("Feature '{}': min={}, max={}", feature, minMax.min, minMax.max);
        }

        return params;
    }

    private Map<String, Double> calculateFeatureImportanceFromRF(RandomForest model, List<String> featureNames) {
        Map<String, Double> importance = new HashMap<>();

        try {
            double[] importanceArray = model.importance();

            if (importanceArray != null && importanceArray.length == featureNames.size()) {
                // Normalize importance scores to sum to 1.0
                double total = 0.0;
                for (double imp : importanceArray) {
                    total += imp;
                }

                for (int i = 0; i < featureNames.size(); i++) {
                    double normalizedImp = total > 0 ? importanceArray[i] / total : 1.0 / featureNames.size();
                    importance.put(featureNames.get(i), normalizedImp);
                }
            } else {
                // Fallback: equal importance
                double equalImp = 1.0 / featureNames.size();
                for (String feature : featureNames) {
                    importance.put(feature, equalImp);
                }
            }
        } catch (Exception e) {
            log.warn("Không thể tính toán feature importance từ Random Forest, sử dụng giá trị mặc định", e);
            // Fallback: equal importance
            double equalImp = 1.0 / featureNames.size();
            for (String feature : featureNames) {
                importance.put(feature, equalImp);
            }
        }

        return importance;
    }

    private double[] extractFeatures(PredictionRequest request, List<String> features,
                                     Map<String, MinMaxValues> normalizationParams) {
        double[] featureVector = new double[features.size()];

        for (int i = 0; i < features.size(); i++) {
            String feature = features.get(i);
            double value = extractFeatureValueFromRequest(request, feature);
            MinMaxValues minMax = normalizationParams.get(feature);
            featureVector[i] = normalize(value, minMax.min, minMax.max);
        }

        return featureVector;
    }

    /**
     * Extract feature value from Customer entity
     */
    private double extractFeatureValue(Customer customer, String featureName) {
        return switch (featureName.toLowerCase()) {
            case "income" -> customer.getIncome() != null ? customer.getIncome() : 0.0;
            case "mntwines" -> customer.getMntWines() != null ? customer.getMntWines() : 0.0;
            case "mntfruits" -> customer.getMntFruits() != null ? customer.getMntFruits() : 0.0;
            case "mntmeatproducts" -> customer.getMntMeatProducts() != null ? customer.getMntMeatProducts() : 0.0;
            case "mntfishproducts" -> customer.getMntFishProducts() != null ? customer.getMntFishProducts() : 0.0;
            case "mntsweetproducts" -> customer.getMntSweetProducts() != null ? customer.getMntSweetProducts() : 0.0;
            case "mntgoldprods" -> customer.getMntGoldProds() != null ? customer.getMntGoldProds() : 0.0;
            case "numwebpurchases" -> customer.getNumWebPurchases() != null ? customer.getNumWebPurchases().doubleValue() : 0.0;
            case "numcatalogpurchases" -> customer.getNumCatalogPurchases() != null ? customer.getNumCatalogPurchases().doubleValue() : 0.0;
            case "numstorepurchases" -> customer.getNumStorePurchases() != null ? customer.getNumStorePurchases().doubleValue() : 0.0;
            case "totalcampaigns" -> getTotalCampaigns(customer);
            case "totalspending" -> getTotalSpending(customer);
            default -> 0.0;
        };
    }

    private double extractFeatureValueFromRequest(PredictionRequest request, String featureName) {
        return switch (featureName.toLowerCase()) {
            case "income" -> request.getIncome() != null ? request.getIncome() : 0.0;
            case "mntwines" -> request.getMntWines() != null ? request.getMntWines() : 0.0;
            case "mntfruits" -> request.getMntFruits() != null ? request.getMntFruits() : 0.0;
            case "mntmeatproducts" -> request.getMntMeatProducts() != null ? request.getMntMeatProducts() : 0.0;
            case "mntfishproducts" -> request.getMntFishProducts() != null ? request.getMntFishProducts() : 0.0;
            case "mntsweetproducts" -> request.getMntSweetProducts() != null ? request.getMntSweetProducts() : 0.0;
            case "mntgoldprods" -> request.getMntGoldProds() != null ? request.getMntGoldProds() : 0.0;
            case "numwebpurchases" -> request.getNumWebPurchases() != null ? request.getNumWebPurchases().doubleValue() : 0.0;
            case "numcatalogpurchases" -> request.getNumCatalogPurchases() != null ? request.getNumCatalogPurchases().doubleValue() : 0.0;
            case "numstorepurchases" -> request.getNumStorePurchases() != null ? request.getNumStorePurchases().doubleValue() : 0.0;
            case "totalcampaigns" -> getTotalCampaignsFromRequest(request);
            case "totalspending" -> getTotalSpendingFromRequest(request);
            default -> 0.0;
        };
    }

    private double normalize(double value, double min, double max) {
        if (max == min) return 0.5;
        return (value - min) / (max - min);
    }



    private String generateRecommendation(int segmentId, Segment segmentEntity) {
        if (segmentEntity != null) {
            if (segmentEntity.getAvgIncome() > 75000 && segmentEntity.getAvgSpending() > 1000) {
                return "Khách hàng có giá trị cao: Cung cấp sản phẩm cao cấp và phần thưởng khách hàng thân thiết độc quyền.";
            } else if (segmentEntity.getResponseRate() > 15) {
                return "Khách hàng có tương tác cao: Tăng tần suất chiến dịch với các ưu đãi được cá nhân hóa.";
            } else if (segmentEntity.getResponseRate() < 5) {
                return "Khách hàng tương tác thấp: Tái kích hoạt với các ưu đãi giới thiệu đặc biệt và khảo sát.";
            } else if (segmentEntity.getAvgSpending() < 200) {
                return "Khách hàng nhạy cảm về giá: Tập trung vào giảm giá và các ưu đãi đáng giá.";
            }
        }

        return "Phân khúc " + segmentId + ": Tiếp tục các chiến dịch marketing thường xuyên và theo dõi mức độ tương tác.";
    }

    private double getTotalCampaigns(Customer c) {
        return (c.getAcceptedCmp1() != null ? c.getAcceptedCmp1() : 0) +
                (c.getAcceptedCmp2() != null ? c.getAcceptedCmp2() : 0) +
                (c.getAcceptedCmp3() != null ? c.getAcceptedCmp3() : 0) +
                (c.getAcceptedCmp4() != null ? c.getAcceptedCmp4() : 0) +
                (c.getAcceptedCmp5() != null ? c.getAcceptedCmp5() : 0);
    }

    private double getTotalSpending(Customer c) {
        return (c.getMntWines() != null ? c.getMntWines() : 0) +
                (c.getMntFruits() != null ? c.getMntFruits() : 0) +
                (c.getMntMeatProducts() != null ? c.getMntMeatProducts() : 0) +
                (c.getMntFishProducts() != null ? c.getMntFishProducts() : 0) +
                (c.getMntSweetProducts() != null ? c.getMntSweetProducts() : 0) +
                (c.getMntGoldProds() != null ? c.getMntGoldProds() : 0);
    }

    private double getTotalCampaignsFromRequest(PredictionRequest r) {
        return (r.getAcceptedCmp1() != null ? r.getAcceptedCmp1() : 0) +
                (r.getAcceptedCmp2() != null ? r.getAcceptedCmp2() : 0) +
                (r.getAcceptedCmp3() != null ? r.getAcceptedCmp3() : 0) +
                (r.getAcceptedCmp4() != null ? r.getAcceptedCmp4() : 0) +
                (r.getAcceptedCmp5() != null ? r.getAcceptedCmp5() : 0);
    }

    private double getTotalSpendingFromRequest(PredictionRequest r) {
        return (r.getMntWines() != null ? r.getMntWines() : 0) +
                (r.getMntFruits() != null ? r.getMntFruits() : 0) +
                (r.getMntMeatProducts() != null ? r.getMntMeatProducts() : 0) +
                (r.getMntFishProducts() != null ? r.getMntFishProducts() : 0) +
                (r.getMntSweetProducts() != null ? r.getMntSweetProducts() : 0) +
                (r.getMntGoldProds() != null ? r.getMntGoldProds() : 0);
    }

    private List<String> getDefaultFeatures() {
        return Arrays.asList(
                "Income",
                "MntWines",
                "MntMeatProducts",
                "MntFishProducts",
                "NumWebPurchases",
                "NumCatalogPurchases",
                "NumStorePurchases",
                "TotalCampaigns"
        );
    }

    private String saveModel(PredictionModelData modelData, String modelId) {
        try {
            String modelDir = mlConfig.getModelDir();
            File dir = new File(modelDir);
            if (!dir.exists() && !dir.mkdirs()) {
                throw new IOException("Không thể tạo thư mục model: " + modelDir);
            }

            String modelPath = modelDir + modelId + ".model";

            try (ObjectOutputStream oos = new ObjectOutputStream(new FileOutputStream(modelPath))) {
                oos.writeObject(modelData);
            }

            log.info("Model saved to: {}", modelPath);
            return modelPath;

        } catch (IOException e) {
            log.error("Error saving model", e);
            throw new RuntimeException("Failed to save model", e);
        }
    }

    private PredictionModelData loadModel(String modelPath) {
        try (ObjectInputStream ois = new ObjectInputStream(new FileInputStream(modelPath))) {
            return (PredictionModelData) ois.readObject();
        } catch (Exception e) {
            log.error("Error loading model from: {}", modelPath, e);
            throw new RuntimeException("Failed to load model", e);
        }
    }


    private static class PredictionModelData implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
        RandomForest randomForest;
        List<String> features;
        Map<String, MinMaxValues> normalizationParams;
        int numSegments;
    }

    private static class MinMaxValues implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
        double min;
        double max;
    }
}
