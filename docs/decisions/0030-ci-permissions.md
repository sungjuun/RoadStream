# 0030. 자동 검사의 권한: 읽기만 하고, 남이 만든 코드는 내용까지 고정한다

- 날짜: 2026-12-24
- 상태: 채택

## 배경
자동 검사에서는 내가 쓰지 않은 코드가 두 군데서 돈다.
- **남이 보낸 PR**: 공개 저장소라 누구나 보낼 수 있고, 합칠지 보기도 전에 그 코드로 테스트가 돈다
- **action**: 저장소를 내려받고 Java 를 까는 것 같은 흔한 단계를 남이 만들어 둔 것이다. `uses:` 한 줄로 가져다 쓴다

이 코드가 저장소를 고칠 권한이나 비밀값을 얻으면, 합치지 않아도 피해가 생긴다.

## 선택지
남이 보낸 PR 을 어떻게 돌릴까
1. `pull_request_target`: 우리 저장소의 권한과 비밀값을 가지고 돈다. PR 에 꼬리표를 다는 것 같은 일을 위한 것이고, 여기서 PR 의 코드를
   실행하면 그 코드가 권한과 비밀값을 얻는다
2. **`pull_request`**: 남의 저장소에서 온 PR 에는 비밀값을 넘기지 않고, 토큰도
   [읽기 전용](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#pull_request)으로 준다

action 의 판을 어떻게 적을까
1. 태그 (`@v7`): 읽기 쉽고 고친 판이 저절로 들어온다. 그런데 태그는 만든 쪽이 다른 커밋으로 옮길 수 있다
2. **커밋 번호 40자리**: 그 커밋의 내용으로 계산한 값이라, 내용이 바뀌면 번호도 달라진다
3. [잠금 파일](https://docs.github.com/en/actions/concepts/security/workflow-dependency-lockfiles)(`actions.lock`): action 이 다시 부르는
   다른 action 까지 고정한다. 만들려면 GitHub CLI 와 확장이 더 필요하다

## 결정
- `pull_request` 로 돌린다. 비밀값은 하나도 두지 않는다
- 토큰의 권한은 `contents: read` 하나다. 내가 올린 커밋에서 돌 때도 같다
- action 은 GitHub 이 직접 만든 다섯 개(checkout, setup-java, setup-python, cache, upload-artifact)만 쓰고 커밋 번호로 고정한다.
  사람이 읽을 수 있게 옆에 판 이름을 적는다
- 새 판은 Dependabot 이 한 달에 한 번 PR 하나로 알려 준다([.github/dependabot.yml](../../.github/dependabot.yml))

## 이유
- **태그가 옮겨진 일이 실제로 있었다**: 2025년 3월, 2만 3천 곳이 넘는 저장소가 쓰던 action(`tj-actions/changed-files`)의 태그들이 비밀값을
  로그에 찍는 커밋으로 [옮겨졌다](https://github.com/advisories/GHSA-mrrh-fwg8-r2c3). 태그로 적어 둔 저장소는 아무것도 고치지 않았는데
  그 코드를 실행했다. 커밋 번호로 적어 둔 곳은 옛 코드를 그대로 썼다.
- **비밀값이 필요 없게 만들었다**: compose 가 요구하는 값은 `.env.example` 의 예시 값으로 채운다. 빌린 컴퓨터 안에서만 쓰고 버린다.
  지킬 것이 없으면 새어 나갈 것도 없다.
- **잠금 파일을 쓰지 않는다**: 다섯 action 의 `action.yml` 을 보니 모두 다른 action 을 부르지 않는다. 커밋 번호만으로 전부 고정된다.
  다른 action 을 부르는 것을 쓰게 되면 다시 본다.
- **고정하면 낡는다**: 번호는 저절로 바뀌지 않으므로 보안 수정도 저절로 들어오지 않는다. 그래서 새 판을 알려 주는 것까지 한 묶음이다.
  무엇이 바뀌었는지 보고 합친다.

## 주의
- 워크플로 문법을 보는 actionlint 는 GitHub 이 만든 것이 아니다. 이미지를 내용의 지문(sha256)으로 고정하고, 인터넷 없이 읽기만 하게
  돌린다. `run:` 에 적은 것이라 Dependabot 이 보지 않는다. 손으로 올린다.
- Gradle 을 받을 때도 공식 배포본의 SHA-256 과 맞는지 본다(`gradle-wrapper.properties` 의 `distributionSha256Sum`). Gradle 판을 올릴 때
  함께 바꾼다.
- Maven, npm, PyPI 의 라이브러리와 Docker 이미지는 판 이름으로만 고정한다.
