package com.microservice.question.service;

import com.microservice.question.dto.CreateQuizWithQuestionsDto;
import com.microservice.question.dto.CustomQuizDto;
import com.microservice.question.dto.QuestionDto;
import com.microservice.question.dto.Response;
import com.microservice.question.feign.QuizServiceClient;
import com.microservice.question.model.Question;
import com.microservice.question.repository.QuestionRepo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class QuestionService {
    @Autowired
    private QuestionRepo questionRepo;

    //All Questions — returns safe DTO without correctAnswer
    @Cacheable(value = "allQuestions")
    public List<QuestionDto> getAllQuestions() {
        try {
            return questionRepo.findAll().stream()
                    .map(this::toDto)
                    .collect(Collectors.toList());
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    //Specific Category of Questions — returns safe DTO without correctAnswer
    @Cacheable(value = "questionsByCategory", key = "#category")
    public List<QuestionDto> getQuestionsByCategory(String category) {
        try {
            return questionRepo.findByCategory(category).stream()
                    .map(this::toDto)
                    .collect(Collectors.toList());
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private QuestionDto toDto(Question q) {
        QuestionDto dto = new QuestionDto();
        dto.setId(q.getId());
        dto.setQuestionTitle(q.getQuestionTitle());
        dto.setOptionA(q.getOptionA());
        dto.setOptionB(q.getOptionB());
        dto.setOptionC(q.getOptionC());
        dto.setOptionD(q.getOptionD());
        return dto;
    }

    //Add a question
    @Caching(evict = {
            @CacheEvict(value = "allQuestions", allEntries = true),
            @CacheEvict(value = "questionsByCategory", key = "#question.category"),
            @CacheEvict(value = "generatedQuestions", allEntries = true)
    })
    public String addQuestion(Question question) {
        questionRepo.save(question);
        return "Question added successfully";
    }

    @Cacheable(value = "generatedQuestions", key = "#category + '-' + #numberOfQuestions")
    public List<Integer> generateQuestions(String category, int numberOfQuestions) {
        List<Integer> questions = questionRepo.findRandomQuestionsByCategory(category,numberOfQuestions);
        return questions;
    }

    @Cacheable(value = "questionsFromId", key = "#ids.toString()")
    public List<QuestionDto> getQuestionsFromId(List<Integer> ids) {
        if (ids == null || ids.isEmpty()) {
            return new ArrayList<>();
        }

        List<QuestionDto> questionDTOS = new ArrayList<>();
        List<Question> questions = new ArrayList<>();

        for (Integer id : ids) {
            if (id != null) {
                questionRepo.findById(id).ifPresent(questions::add);
            }
        }
        for (Question question : questions) {
            QuestionDto questionDTO = new QuestionDto();
            questionDTO.setId(question.getId());
            questionDTO.setQuestionTitle(question.getQuestionTitle());
            questionDTO.setOptionA(question.getOptionA());
            questionDTO.setOptionB(question.getOptionB());
            questionDTO.setOptionC(question.getOptionC());
            questionDTO.setOptionD(question.getOptionD());

            questionDTOS.add(questionDTO);
        }

        return questionDTOS;
    }

    //score depends on user answer so it is not cacheable
    public Integer getScore(List<Response> responses) {
        if (responses == null || responses.isEmpty()) {
            return 0;
        }

        int correct = 0;

        for (Response response : responses) {
            if (response == null || response.getResponse() == null) {
                continue;
            }
            Question question = questionRepo.findById(response.getId()).orElse(null);
            if (question != null && question.getCorrectAnswer() != null) {
                if (response.getResponse().trim().equalsIgnoreCase(question.getCorrectAnswer().trim())) {
                    correct++;
                }
            }
        }
        return correct;
    }

    @Autowired
    private QuizServiceClient quizServiceClient;

    @Caching(evict = {
            @CacheEvict(value = "allQuestions", allEntries = true),
            @CacheEvict(value = "questionsByCategory", key = "#request.category"),
            @CacheEvict(value = "generatedQuestions", allEntries = true),
            @CacheEvict(value = "questionsFromId", allEntries = true)
    })
    public ResponseEntity<String> createQuizWithQuestions(CreateQuizWithQuestionsDto request) {
        try {
            //Validate that all questions belong to the stated category
            boolean categoryMismatch = request.getQuestions().stream()
                    .anyMatch(q -> q.getCategory() != null
                            && !q.getCategory().equals(request.getCategory()));

            if (categoryMismatch) {
                return new ResponseEntity<>(
                        "All questions must match the quiz category: " + request.getCategory(),
                        HttpStatus.BAD_REQUEST
                );
            }

            //Force category on each question to match quiz category
            request.getQuestions().forEach(q -> q.setCategory(request.getCategory()));

            //Save all questions and collect their generated IDs
            List<Question> savedQuestions = questionRepo.saveAll(request.getQuestions());
            List<Integer> questionIds = savedQuestions.stream()
                    .map(Question::getId)
                    .collect(Collectors.toList());

            //Call quiz service to create the quiz with these IDs
            CustomQuizDto customQuizDto = new CustomQuizDto(
                    request.getQuizTitle(),
                    request.getCategory(),
                    questionIds,
                    request.getDuration()
            );

            ResponseEntity<String> quizResponse = quizServiceClient.createCustomQuiz(customQuizDto);

            if (quizResponse.getStatusCode().is2xxSuccessful()) {
                return new ResponseEntity<>(
                        "Quiz created successfully with " + questionIds.size() + " questions",
                        HttpStatus.CREATED
                );
            } else {
                //Questions saved but quiz creation failed — log this or handle rollback
                return new ResponseEntity<>(
                        "Questions saved but quiz creation failed: " + quizResponse.getBody(),
                        HttpStatus.INTERNAL_SERVER_ERROR
                );
            }

        } catch (Exception e) {
            return new ResponseEntity<>(
                    "Failed to create quiz: " + e.getMessage(),
                    HttpStatus.INTERNAL_SERVER_ERROR
            );
        }
    }
}
