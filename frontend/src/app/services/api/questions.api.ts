import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, map } from 'rxjs';

import {
  AnswerInput,
  AnswersResponse,
  Question,
  QuestionDto,
  QuestionOption,
  QuestionStatus,
  StoredAnswer,
} from './questions.models';

function parse<T>(text: string | null, fallback: T): T {
  if (!text) return fallback;
  try {
    return JSON.parse(text) as T;
  } catch {
    return fallback;
  }
}

/** Parses the JSON text fields of a question. */
export function toQuestion(dto: QuestionDto): Question {
  const options = parse<Partial<QuestionOption>[]>(dto.options, []);
  return {
    ...dto,
    options: Array.isArray(options)
      ? options.filter((o) => typeof o?.label === 'string').map((o) => ({ label: o.label!, implies: o.implies ?? null }))
      : [],
    answer: parse<StoredAnswer | null>(dto.answer, null),
  };
}

/** Escalated questions of the active datasource, and the answers to them. */
@Injectable({ providedIn: 'root' })
export class QuestionsApi {
  private readonly http = inject(HttpClient);

  list(filter: { schema?: string; relation?: string; status?: QuestionStatus } = {}): Observable<Question[]> {
    let params = new HttpParams();
    if (filter.schema) params = params.set('schema', filter.schema);
    if (filter.relation) params = params.set('relation', filter.relation);
    if (filter.status) params = params.set('status', filter.status);
    return this.http.get<QuestionDto[]>('/api/questions', { params }).pipe(map((list) => list.map(toQuestion)));
  }

  /**
   * All or nothing: a 400 carries the problems by question id, a 409 means a metadata harvest runs. The answers are
   * recorded as the logged-in user's.
   */
  answer(answers: AnswerInput[]): Observable<AnswersResponse> {
    return this.http.post<AnswersResponse>('/api/questions/answers', { answers });
  }
}
