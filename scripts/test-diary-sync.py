"""Run only against the isolated local test service on 17881 (writes synthetic rows)."""
import json
import uuid
import os
import urllib.request as http
from urllib.error import HTTPError

opener = http.build_opener(http.ProxyHandler({}))


def request(path, body=None, method='GET', status=200, mime='application/json', auth=True, resource='db/diary'):
    headers = {'Content-Type': mime}
    if auth:
        headers['Authorization'] = 'Bearer ' + token
    if isinstance(body, dict):
        body = json.dumps(body).encode()
    req = http.Request('http://127.0.0.1:17881/api/'+resource+'/'+path, body, headers, method=method)
    try:
        with opener.open(req, timeout=10) as res:
            assert res.status == status
            if res.headers.get_content_type() == 'application/octet-stream':
                return res.read()
            payload = json.load(res)
            assert payload['status'] == 'success'
            return payload['data']
    except HTTPError as e:
        assert e.code == status, (path, e.code, status)


def check():
    key = str(uuid.uuid4())
    name = '2026_' + key + '_' + str(uuid.uuid4()) + '.jpg'
    endpoint = 'sync/' + key
    body = dict(diaryId=key, logTime='2026-01-02', createTime='2026-01-02 01:02:03',
                logWeek='星期五', logLunar='冬月', address='', imageUrls=[name], editorContent='本机测试')
    data = dict(body=body, base=0, operation=str(uuid.uuid4()))
    request('changes', status=401, auth=False)
    request(endpoint, data, 'PUT', 422)
    mime = 'multipart/form-data; boundary=test-boundary'
    part = b'--test-boundary\r\nContent-Disposition: form-data; name="file"; filename="test.jpg"\r\n\r\n'
    upload = 'photo?diaryId='+key+'&name='+name
    for content, status in [(b'photo',200), (b'photo',200), (b'other',409)]:
        request(upload,part+content+b'\r\n--test-boundary--\r\n','POST',status,mime)
    assert request('photo?name='+name) == b'photo'
    request(endpoint, status=404)
    seq = request(endpoint, data, 'PUT')
    assert request(endpoint) == dict(seq=seq, deleted=False, body=body)
    assert request(endpoint, data, 'PUT') == seq
    body['editorContent'] = '修改'
    request(endpoint,data,'PUT',409)
    data['operation'] = str(uuid.uuid4())
    request(endpoint,data,'PUT',409)
    data['base'] = seq
    seq2 = request(endpoint,data,'PUT')
    assert seq2 > seq
    epoch = request('changes')['epoch']
    page = request(f'changes?after={seq}&epoch={epoch}')
    assert page['changes'] == [dict(seq=seq2,deleted=False,body=body)]
    request(f'{endpoint}?base={seq}', method='DELETE',status=409)
    for _ in range(2):
        assert request(f'{endpoint}?base={seq2}', method='DELETE')
    request(endpoint,data,'PUT',409)
    deleted = request(f'changes?after={seq2}&epoch={epoch}')['changes'][0]
    assert request(endpoint) == deleted
    assert deleted['deleted'] and deleted['body']['editorContent'] == ''
    print('PASS: photo retry, missing photo, version checks, incremental read, tombstone, auth')


def check_todo():
    def todo(*args, **kwargs):
        return request(*args, resource='todo', **kwargs)

    endpoint = 'sync/' + str(uuid.uuid4())
    body = dict(title='offline', priority='HIGH', status='PENDING', tagsJson='["tag"]')
    data = dict(operation=str(uuid.uuid4()), base=0, body=body)
    todo('changes', status=401, auth=False)
    todo(endpoint, dict(data, body=dict(body, tagsJson='invalid')), 'PUT', 400)
    todo(endpoint, dict(data, body=dict(body, sourceDiaryId=str(uuid.uuid4()))), 'PUT', 422)
    todo(endpoint, status=404)
    first = todo(endpoint, data, 'PUT')
    assert todo(endpoint) == first
    assert todo(endpoint, data, 'PUT') == first
    assert first['body']['title'] == body['title']
    epoch = todo('changes')['epoch']
    data['operation'] = str(uuid.uuid4())
    todo(endpoint, data, 'PUT', 409)
    data['base'] = first['seq']
    body['status'] = 'COMPLETED'
    done = todo(endpoint, data, 'PUT')
    assert done['body']['completedAt']
    assert todo(f"changes?epoch={epoch}&after={first['seq']}")['changes'] == [done]
    delete = dict(base=done['seq'], operation=str(uuid.uuid4()), deleted=True)
    removed = todo(endpoint, delete, 'PUT')
    assert todo(endpoint) == removed
    assert removed['deleted'] and todo(endpoint, delete, 'PUT') == removed
    print('PASS: todo create, replay, conflict, complete, delta, delete')


def pair(code, status):
    req = http.Request('http://127.0.0.1:17881/auth/android/pair',
                       json.dumps(dict(code=code)).encode(), {'Content-Type': 'application/json'})
    try:
        with opener.open(req, timeout=10) as res:
            assert res.status == status and 'no-store' in res.headers['Cache-Control']
            grant = json.load(res)['data']
            if grant['owner'] != 'offline_test':
                raise RuntimeError('Only offline_test may run this test')
            return grant['token']
    except HTTPError as error:
        assert error.code == status


if __name__ == '__main__':
    code = os.environ['TEST_PAIR_CODE']
    token = 'offline_test'
    request('changes', status=401)
    token = pair(code, 200)
    pair(code, 401)
    print('PASS: fixed token rejected, one-time pairing, replay rejected')
    check()
    check_todo()
