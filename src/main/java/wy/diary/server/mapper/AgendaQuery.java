package wy.diary.server.mapper;

import java.time.LocalDate;

public record AgendaQuery(String openId, String view, LocalDate today, String query, boolean important,
                          LocalDate start, LocalDate end, String status, int offset, int limit) {}
