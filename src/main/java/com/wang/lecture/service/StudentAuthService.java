package com.wang.lecture.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.wang.lecture.common.PasswordUtil;
import com.wang.lecture.common.Result;
import com.wang.lecture.entity.Student;
import com.wang.lecture.mapper.StudentMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

@Service
public class StudentAuthService {

    private final StudentMapper studentMapper;
    private final Map<String, String> tokenStore = new ConcurrentHashMap<>();

    public StudentAuthService(StudentMapper studentMapper) {
        this.studentMapper = studentMapper;
    }

    public Result<Map<String, Object>> register(String studentNo, String name,
                                                String college, String majorClass, String password) {
        if (studentNo == null || !studentNo.trim().matches("[A-Za-z0-9]{6,20}")) {
            return Result.fail("学号须为 6～20 位数字或字母");
        }
        if (name == null || name.isBlank()) {
            return Result.fail("姓名不能为空");
        }
        if (college == null || college.isBlank()) {
            return Result.fail("学院不能为空");
        }
        if (majorClass == null || majorClass.isBlank()) {
            return Result.fail("专业班级不能为空");
        }
        if (password == null || password.length() < 6) {
            return Result.fail("密码长度不能少于 6 位");
        }

        String normalizedNo = studentNo.trim();
        QueryWrapper<Student> check = new QueryWrapper<>();
        check.eq("student_no", normalizedNo);
        if (studentMapper.selectCount(check) > 0) {
            return Result.fail("该学号已注册，请直接登录");
        }

        Student student = new Student();
        student.setStudentNo(normalizedNo);
        student.setName(name.trim());
        student.setCollege(college.trim());
        student.setMajorClass(majorClass.trim());
        student.setPasswordHash(PasswordUtil.hash(password));
        student.setCreditScore(100);
        student.setNoShowCount(0);
        studentMapper.insert(student);

        String token = issueToken(normalizedNo);
        return Result.ok(buildProfilePayload(student, token));
    }

    public Result<Map<String, Object>> login(String studentNo, String password) {
        if (studentNo == null || studentNo.isBlank() || password == null || password.isBlank()) {
            return Result.fail("学号和密码不能为空");
        }
        QueryWrapper<Student> query = new QueryWrapper<>();
        query.eq("student_no", studentNo.trim());
        Student student = studentMapper.selectOne(query);
        if (student == null || !PasswordUtil.matches(password, student.getPasswordHash())) {
            return Result.fail("学号或密码错误");
        }

        String token = issueToken(student.getStudentNo());
        return Result.ok(buildProfilePayload(student, token));
    }

    public String getStudentNoByToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        return tokenStore.get(token);
    }

    public Result<Map<String, Object>> me(String token) {
        String studentNo = getStudentNoByToken(token);
        if (studentNo == null) {
            return Result.fail("请先登录学生账号");
        }
        Student student = findByStudentNo(studentNo);
        if (student == null) {
            return Result.fail("学生账号不存在");
        }
        return Result.ok(buildProfilePayload(student, token));
    }

    public void logout(String token) {
        if (token != null) {
            tokenStore.remove(token);
        }
    }

    public Student findByStudentNo(String studentNo) {
        return studentMapper.selectOne(new QueryWrapper<Student>().eq("student_no", studentNo));
    }

    public List<Map<String, Object>> listAllForAdmin() {
        List<Student> students = studentMapper.selectList(new QueryWrapper<Student>().orderByAsc("id"));
        return students.stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("studentNo", s.getStudentNo());
            m.put("name", s.getName());
            m.put("college", s.getCollege());
            m.put("majorClass", s.getMajorClass());
            m.put("creditScore", s.getCreditScore());
            m.put("noShowCount", s.getNoShowCount());
            m.put("restricted", s.getCreditScore() != null && s.getCreditScore() < 60);
            return m;
        }).toList();
    }

    public Result<String> restoreCredit(String studentNo) {
        Student student = findByStudentNo(studentNo);
        if (student == null) {
            return Result.fail("未找到该学号学生");
        }
        student.setCreditScore(100);
        student.setNoShowCount(0);
        studentMapper.updateById(student);
        return Result.ok("已将学生 " + student.getName() + "（" + studentNo + "）的信用分恢复为 100 分");
    }

    private String issueToken(String studentNo) {
        String token = UUID.randomUUID().toString().replace("-", "");
        tokenStore.put(token, studentNo);
        return token;
    }

    private Map<String, Object> buildProfilePayload(Student student, String token) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("token", token);
        payload.put("studentNo", student.getStudentNo());
        payload.put("name", student.getName());
        payload.put("college", student.getCollege());
        payload.put("majorClass", student.getMajorClass());
        payload.put("creditScore", student.getCreditScore());
        payload.put("noShowCount", student.getNoShowCount());
        return payload;
    }
}
